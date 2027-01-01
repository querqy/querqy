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

import querqy.regex.ActiveState.SuffixActiveState;
import querqy.regex.MatchResult.GroupMatch;
import querqy.regex.NFAState.GroupEnd;
import querqy.regex.NFAState.GroupStart;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;

public class NFAMatcher<T> {

    private Set<ActiveState<T>> epsilonClosure(final Set<ActiveState<T>> states, final int position,
                                               final MatchBudget budget) {
        final Set<ActiveState<T>> closure = new HashSet<>(states);
        final Deque<ActiveState<T>> stack = new ArrayDeque<>(states);

        while (!stack.isEmpty()) {
            final ActiveState<T> cur = stack.pop();
            final NFAState.SuffixTransition<T> suffixTransition;
            final int groupDelta;
            if (cur instanceof SuffixActiveState<T> suffixActiveState) {
                suffixTransition = suffixActiveState.suffixTransition;
                groupDelta = suffixTransition.groupsBeforeSuffix();
            } else {
                suffixTransition = null;
                groupDelta = 0;
            }

            final NFAState<T> s = cur.state;

            for (final NFAState<T> next : s.epsilonTransitions) {

                // copy FIRST
                CaptureEvents cap = cur.captures.copy();

                // THEN apply group markers of *next*
                for (final GroupStart gs : next.groupStarts) {
                    cap.start.put(gs.group() + groupDelta, position);
                }
                for (final GroupEnd ge : next.groupEnds) {
                    cap.end.put(ge.group() + groupDelta, position);
                }

                final ActiveState<T> ns = groupDelta > 0
                        ? new SuffixActiveState<>(next, cap, suffixTransition) : new ActiveState<>(next, cap);

                budget.charge();
                if (closure.add(ns)) {
                    budget.checkActiveStates(closure.size());
                    stack.push(ns);
                }
            }


            for (final NFAState.SuffixTransition<T> sTransition: s.getSuffixTransitions()) {
                // copy FIRST
                CaptureEvents cap = cur.captures.copy();

                // THEN apply group markers of *next*
                for (final GroupStart gs : sTransition.suffix().start().groupStarts) {
                    cap.start.put(gs.group() + sTransition.groupsBeforeSuffix(), position);
                }
                for (final GroupEnd ge : sTransition.suffix().start().groupEnds) {
                    cap.end.put(ge.group() +  sTransition.groupsBeforeSuffix(), position);
                }

                final SuffixActiveState<T> ns = new SuffixActiveState<>(sTransition.suffix().start(), cap, sTransition);

                budget.charge();
                if (closure.add(ns)) {
                    budget.checkActiveStates(closure.size());
                    stack.push(ns);
                }
            }

        }

        return closure;
    }

    private static Map<Integer, GroupMatch> materializeGroups(final CaptureEvents events, final int groupCount,
                                                              final CharSequence input, final CharSequence group0) {
        final Map<Integer, GroupMatch> result = new HashMap<>();

        // group 0 = whole match
        result.put(0, new GroupMatch(group0, 0));

        for (int g = 1; g <= groupCount; g++) {
            final Integer s = events.start.get(g);
            final Integer e = events.end.get(g);
            if (s != null && e != null && s <= e) {
                result.put(g, new GroupMatch(input.subSequence(s, e), s));
            }
        }
        return result;
    }

    private ActiveState<T> fromCapture(final NFAState<T> state, CaptureEvents cap, final ActiveState<T> source, final int currentPos) {
        final ActiveState<T> copy;
        final int groupDelta;
        if (source instanceof ActiveState.SuffixActiveState<T> suffixActiveState) {
            copy = new SuffixActiveState<>(state, cap.copy(), suffixActiveState.suffixTransition);
            groupDelta = suffixActiveState.suffixTransition.groupsBeforeSuffix();
        } else {
            copy = new ActiveState<T>(state, cap.copy());
            groupDelta = 0;
        }

        for (final GroupEnd groupEnd: state.groupEnds) {
            copy.captures.end.put(groupEnd.group() + groupDelta, currentPos + 1);
        }
        return copy;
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
     * @param budget Every active state created is charged to this budget
     * @return The matches
     * @throws RegexLimitExceededException if the budget runs out or the active-state set grows too large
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
     * but the shared prefixes are only processed once, and processing stops as soon as no state is active any
     * more.
     * </p>
     *
     * @param start The start state
     * @param input The input
     * @param ends The end positions of the prefixes, in ascending order
     * @param budget Every active state created is charged to this budget
     * @return One set of matches per end position, in the order of {@code ends}
     * @throws RegexLimitExceededException if the budget runs out or the active-state set grows too large
     */
    public List<Set<MatchResult<T>>> matchPrefixes(final NFAState<T> start, final CharSequence input,
                                                   final int[] ends, final MatchBudget budget) {
        return run(start, input, 0, ends, budget, end -> input.subSequence(0, end));
    }

    private List<Set<MatchResult<T>>> run(final NFAState<T> start, final CharSequence input, final int offset,
                                          final int[] ends, final MatchBudget budget,
                                          final IntFunction<CharSequence> group0) {

        final List<Set<MatchResult<T>>> results = new ArrayList<>(ends.length);

        // deal with start node:
        final CaptureEvents capStart = new CaptureEvents();

        for (final GroupStart gs : start.groupStarts) {
            capStart.start.put(gs.group(), offset);
        }
        for (final GroupEnd ge : start.groupEnds) {
            capStart.end.put(ge.group(), offset);
        }

        budget.charge();
        Set<ActiveState<T>> current = epsilonClosure(Set.of(new ActiveState<>(start, capStart)), offset, budget);

        int pos = offset;
        for (final int end : ends) {

            for (; pos < end; pos++) {
                final char c = input.charAt(pos);
                final Set<ActiveState<T>> next = new HashSet<>();

                for (final ActiveState<T> as : current) {
                    final NFAState<T> s = as.state;
                    final CaptureEvents cap = as.captures;

                    // literal transitions
                    final Set<NFAState<T>> literalTargets = s.charTransitions.get(c);
                    if (literalTargets != null) {
                        for (final NFAState<T> t: literalTargets) {
                            budget.charge();
                            next.add(fromCapture(t, cap, as, pos));
                        }
                    }

                    for (final CharClassTransition<T> t: s.charClassTransitions) {
                        if (t.predicate().matches(c)) {
                            budget.charge();
                            next.add(fromCapture(t.target(), cap, as, pos));
                        }
                    }

                }

                if (next.isEmpty()) {
                    // TODO suffixes
                    // No state is active: neither this nor any longer prefix can match
                    while (results.size() < ends.length) {
                        results.add(new HashSet<>());
                    }
                    return results;
                }

                budget.checkActiveStates(next.size());
                current = epsilonClosure(next, pos + 1, budget);
            }

            // collect matches from all accepting states
            final Set<MatchResult<T>> matches = new HashSet<>();
            CharSequence whole = null;
            for (final ActiveState<T> as: current) {
                for (final RegexEntry<T> re: as.getAccepting()) {
                    if (whole == null) {
                        whole = group0.apply(end);
                    }
                    matches.add(new MatchResult<>(re.value(), materializeGroups(as.captures, re.groupCount(), input,
                            whole)));
                }
            }
            results.add(matches);
        }

        return results;
    }

}
