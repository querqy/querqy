/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * Copyright 2026 Querqy Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package querqy.regex;

import querqy.regex.MatchResult.GroupMatch;
import querqy.regex.NFAState.GroupEnd;
import querqy.regex.NFAState.GroupStart;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.function.IntUnaryOperator;

/**
 * Matches an input against an NFA, simulating all paths through the NFA in lockstep (a Pike VM).
 * <p>
 * Each path ("thread") is an NFA state plus the capture positions recorded along the path. Threads are kept in
 * priority order: the order of the NFA's transitions, which the {@link NFACompiler} creates so that quantifiers
 * are greedy and alternatives are tried from left to right. At each position, at most one thread per NFA state is
 * kept - the one with the highest priority. Threads that reach the same state have the same future, so dropping
 * the lower-priority ones loses no matches, and the work per input character is bounded by the size of the NFA.
 * </p>
 * <p>
 * The matcher runs in 'set mode': it reports every pattern (rule) that matches, each with the captures of its
 * highest-priority matching thread. This gives the same captures as leftmost-first backtracking engines like
 * {@link java.util.regex}.
 * </p>
 * <p>
 * The matcher holds no state and can be shared between threads.
 * </p>
 */
public class NFAMatcher<T> {

    /**
     * A path through the NFA: the current state and the captures recorded so far.
     */
    private record NFAThread<T>(NFAState<T> state, Captures captures) {}

    /**
     * An entry of the depth-first search in {@link #addThread}: either a state to enter, or - for an accepting state
     * whose outgoing transitions have all been explored - the acceptance of that state.
     */
    private record StackEntry<T>(NFAState<T> state, Captures captures, boolean acceptance) {}

    /**
     * The threads at one input position, in priority order.
     *
     * @param threads The threads, used to consume the next input character
     * @param accepting The threads in accepting states, in priority order, used to collect the matches
     */
    private record ThreadList<T>(List<NFAThread<T>> threads, List<NFAThread<T>> accepting,
                                 Set<NFAState<T>> visited) {

        ThreadList() {
            this(new ArrayList<>(), new ArrayList<>(), Collections.newSetFromMap(new IdentityHashMap<>()));
        }
    }

    /**
     * Adds a thread for the given state, and for all states reachable from it via epsilon transitions, to the
     * list, in priority order (depth-first, in transition order). States that are already in the list (visited)
     * are skipped. Group markers are applied when a state is entered.
     * <p>
     * Accepting a match in a state means that the pattern ends there, which is the path of lowest priority out of
     * that state: a greedy quantifier at the end of a pattern prefers to continue. So the acceptance of a state is
     * recorded after everything reachable from it via epsilon transitions (post-order).
     * </p>
     */
    private void addThread(final ThreadList<T> list, final NFAState<T> state, final Captures captures,
                           final int position, final MatchBudget budget) {

        final Deque<StackEntry<T>> stack = new ArrayDeque<>();
        stack.push(new StackEntry<>(state, captures, false));

        while (!stack.isEmpty()) {
            final StackEntry<T> entry = stack.pop();
            final NFAState<T> s = entry.state();
            if (entry.acceptance()) {
                list.accepting().add(new NFAThread<>(s, entry.captures()));
                continue;
            }
            budget.charge();
            if (!list.visited().add(s)) {
                continue;
            }

            Captures caps = entry.captures();
            for (final GroupStart gs : s.groupStarts) {
                caps = caps.withStart(gs.group(), position);
            }
            for (final GroupEnd ge : s.groupEnds) {
                caps = caps.withEnd(ge.group(), position);
            }

            list.threads().add(new NFAThread<>(s, caps));
            budget.checkActiveStates(list.threads().size());

            if (!s.accepting.isEmpty()) {
                // popped after all successors have been explored
                stack.push(new StackEntry<>(s, caps, true));
            }

            // push in reverse order so that the first transition is explored first
            final int size = s.epsilonTransitions.size();
            if (size == 1) {
                stack.push(new StackEntry<>(s.epsilonTransitions.iterator().next(), caps, false));
            } else if (size > 1) {
                final List<NFAState<T>> targets = new ArrayList<>(s.epsilonTransitions);
                for (int i = size - 1; i >= 0; i--) {
                    stack.push(new StackEntry<>(targets.get(i), caps, false));
                }
            }
        }
    }

    private static Map<Integer, GroupMatch> materializeGroups(final Captures threadCaptures, final RegexEntry<?> entry,
                                                              final int offset, final CharSequence input,
                                                              final CharSequence group0) {
        final Map<Integer, GroupMatch> result = new HashMap<>();

        // group 0 = whole match
        result.put(0, new GroupMatch(group0, 0));

        // The markers of the pattern's own start state, if it was merged into the shared start state, come first:
        // any marker that the thread recorded later takes precedence.
        Captures initial = Captures.EMPTY;
        for (final int g : entry.initialGroupStarts()) {
            initial = initial.withStart(g, offset);
        }
        for (final int g : entry.initialGroupEnds()) {
            initial = initial.withEnd(g, offset);
        }
        final IntUnaryOperator initialStart = initial::start;
        final IntUnaryOperator initialEnd = initial::end;

        final int groupCount = entry.groupCount();
        for (int g = 1; g <= groupCount; g++) {
            final int s = threadCaptures.startOrElse(g, initialStart);
            final int e = threadCaptures.endOrElse(g, initialEnd);
            if (Captures.isSet(s) && Captures.isSet(e) && s <= e) {
                result.put(g, new GroupMatch(input.subSequence(s, e), s));
            }
        }
        return result;
    }

    public Set<MatchResult<T>> matchAll(final NFAState<T> start, final CharSequence input, final int offset) {
        return matchAll(start, input, offset, MatchBudget.unlimited());
    }

    /**
     * Finds all matches of the NFA against the whole input from the given offset.
     *
     * @param start The start state
     * @param input The input
     * @param offset The offset in the input
     * @param budget Every thread created is charged to this budget
     * @return The matches, at most one per pattern
     * @throws RegexLimitExceededException if the budget runs out or the number of threads grows too large
     */
    public Set<MatchResult<T>> matchAll(final NFAState<T> start, final CharSequence input, final int offset,
                                        final MatchBudget budget) {
        final List<Set<MatchResult<T>>> results = run(start, input, offset, new int[] {input.length()}, budget,
                end -> input);
        return results.getFirst();
    }

    /**
     * Matches the prefixes of the input that end at the given positions, in a single pass over the input.
     * <p>
     * The result for {@code ends[i]} is the same as {@code matchAll(start, input.subSequence(0, ends[i]), 0)},
     * but the shared prefixes are only processed once, and processing stops as soon as no thread is left.
     * </p>
     *
     * @param start The start state
     * @param input The input
     * @param ends The end positions of the prefixes, in ascending order
     * @param budget Every thread created is charged to this budget
     * @return One set of matches per end position, in the order of {@code ends}
     * @throws RegexLimitExceededException if the budget runs out or the number of threads grows too large
     */
    public List<Set<MatchResult<T>>> matchPrefixes(final NFAState<T> start, final CharSequence input,
                                                   final int[] ends, final MatchBudget budget) {
        return run(start, input, 0, ends, budget, end -> input.subSequence(0, end));
    }

    private List<Set<MatchResult<T>>> run(final NFAState<T> start, final CharSequence input, final int offset,
                                          final int[] ends, final MatchBudget budget,
                                          final IntFunction<CharSequence> group0) {

        final List<Set<MatchResult<T>>> results = new ArrayList<>(ends.length);

        ThreadList<T> current = new ThreadList<>();
        addThread(current, start, Captures.EMPTY, offset, budget);

        int pos = offset;
        for (final int end : ends) {

            for (; pos < end; pos++) {
                final char c = input.charAt(pos);
                final ThreadList<T> next = new ThreadList<>();

                for (final NFAThread<T> thread : current.threads()) {
                    final NFAState<T> s = thread.state();

                    final Set<NFAState<T>> literalTargets = s.charTransitions.get(c);
                    if (literalTargets != null) {
                        for (final NFAState<T> target : literalTargets) {
                            addThread(next, target, thread.captures(), pos + 1, budget);
                        }
                    }

                    for (final CharClassTransition<T> t : s.charClassTransitions) {
                        if (t.predicate().matches(c)) {
                            addThread(next, t.target(), thread.captures(), pos + 1, budget);
                        }
                    }
                }

                if (next.threads().isEmpty()) {
                    // No thread is left: neither this nor any longer prefix can match
                    while (results.size() < ends.length) {
                        results.add(new HashSet<>());
                    }
                    return results;
                }

                current = next;
            }

            results.add(collectMatches(current.accepting(), input, offset, end, group0));
        }

        return results;
    }

    /**
     * Collects the matches of the accepting threads (in priority order): for each pattern, the highest-priority
     * thread wins.
     */
    private Set<MatchResult<T>> collectMatches(final List<NFAThread<T>> threads, final CharSequence input,
                                               final int offset,
                                               final int end, final IntFunction<CharSequence> group0) {
        final Set<MatchResult<T>> matches = new HashSet<>();
        Set<Integer> matchedRules = null;
        CharSequence whole = null;
        for (final NFAThread<T> thread : threads) {
            for (final RegexEntry<T> entry : thread.state().accepting) {
                if (matchedRules == null) {
                    matchedRules = new HashSet<>();
                    whole = group0.apply(end);
                }
                if (matchedRules.add(entry.ruleId())) {
                    matches.add(new MatchResult<>(entry.value(), materializeGroups(thread.captures(),
                            entry, offset, input, whole)));
                }
            }
        }
        return matches;
    }

}
