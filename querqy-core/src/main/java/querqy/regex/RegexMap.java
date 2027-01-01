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


import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;

/**
 * Maps regular expressions to values and finds all values whose pattern matches an input, in a single pass over
 * the input.
 * <p>
 * All patterns are compiled into one NFA. To keep the number of NFA states that are active at the same time low,
 * patterns share states where this doesn't change their matches:
 * </p>
 * <ul>
 *     <li>The start states of patterns are merged into one start state where possible, so that an input character
 *     only reaches the patterns that can start with it.</li>
 *     <li>Patterns that start with the same literal characters share the states for these characters, like a trie,
 *     so that the input only reaches the patterns whose literal prefix it matches so far.</li>
 *     <li>A leading loop over one character class - such as {@code .*}, {@code [a-z]+}, {@code \d+}, or one of
 *     these as the only content of a group, like {@code (.*)} - is compiled once and shared by all patterns that
 *     start with it. Classes count as the same if they match the same characters, so {@code [a-zA-Z0-9]+} and
 *     {@code [0-9A-Za-z]+} share a loop. The rest of each pattern is attached to the shared loop's exit state,
 *     again merging start states where possible. Without this, every such pattern would keep its own loop active
 *     at every position of the input.</li>
 * </ul>
 */
public class RegexMap<T> {

    protected NFAState<T> prefixlessStart = new NFAState<>();
    protected final NFAMatcher<T> matcher = new NFAMatcher<>();

    protected final RegexLimits limits;
    private long totalStates = 0L;
    private int ruleCount = 0;

    private final boolean shareStates;
    // exit states of the shared leading loops, by key (see SharedHead)
    private final Map<String, NFAState<T>> sharedHeadExits = new HashMap<>();
    // the trie nodes that follow a state, by character (see mergeInto)
    private final Map<NFAState<T>, Map<Character, NFAState<T>>> trieChildren = new IdentityHashMap<>();

    public RegexMap() {
        this(RegexLimits.DEFAULTS);
    }

    public RegexMap(final RegexLimits limits) {
        this(limits, true);
    }

    /**
     * @param limits The limits
     * @param shareStates Whether to share leading loops and literal prefixes across patterns. Only for tests and
     *                    calibration, which compare matching with and without sharing.
     */
    RegexMap(final RegexLimits limits, final boolean shareStates) {
        this.limits = Objects.requireNonNull(limits, "limits must not be null");
        this.shareStates = shareStates;
    }

    /**
     * Adds a pattern. Inputs match a pattern only if the pattern matches the whole input.
     *
     * @param patternString The pattern
     * @param value The value to return for inputs that match the pattern
     * @throws IllegalArgumentException if the pattern is invalid
     * @throws RegexLimitExceededException if the pattern exceeds one of the {@link RegexLimits}. Nothing is added
     *                                     in this case.
     */
    public void put(final String patternString, final T value) {

        final RegexParser parser = new RegexParser(limits);

        // Parse and size-check before compiling anything, so that a rejected pattern leaves no trace and never
        // allocates its NFA.
        final List<Symbol> ast = parser.parse(patternString);
        final long patternStates = checkedEstimate(ast, patternString);

        final SharedHead head = shareStates ? SharedHead.of(ast) : null;
        final List<Symbol> remainder;
        final long newStates;
        if (head != null) {
            remainder = ast.subList(1, ast.size());
            // the shared loop is counted once, when it is first used
            newStates = NFACompiler.estimateStates(remainder, Long.MAX_VALUE)
                    + (sharedHeadExits.containsKey(head.key()) ? 0 : head.states());
        } else {
            remainder = ast;
            newStates = patternStates;
        }

        if (totalStates + newStates > limits.maxStatesTotal()) {
            throw new RegexLimitExceededException(RegexLimits.Limit.MAX_STATES_TOTAL, limits.maxStatesTotal(),
                    "Pattern '" + patternString + "' would raise the total number of NFA states to "
                            + (totalStates + newStates) + ", which is more than "
                            + RegexLimits.Limit.MAX_STATES_TOTAL.getSettingName() + "=" + limits.maxStatesTotal());
        }

        final NFACompiler<T> compiler = new NFACompiler<>();
        final NFAFragment<T> nfaFragment = compiler.compileSequence(remainder);

        final RegexEntry<T> entry;
        if (head != null) {
            entry = new RegexEntry<>(value, parser.getGroupCount(), ruleCount++);
            attachToSharedHead(head, nfaFragment, compiler);
        } else if (isMergeable(nfaFragment.start)) {
            // Note: if the fragment's start state is also an accepting state (the pattern matches the empty
            // string), its accepting entry stays with the merged-away start state, so the pattern never matches
            // the empty input. This is known and accepted: no caller matches empty input.

            // The start state's group markers belong to this pattern only, so they can't move to the shared start
            // state. The matcher applies them from the entry instead.
            entry = new RegexEntry<>(value, parser.getGroupCount(), ruleCount++,
                    nfaFragment.start.groupStarts.stream().map(NFAState.GroupStart::group).toList(),
                    nfaFragment.start.groupEnds.stream().map(NFAState.GroupEnd::group).toList());
            mergeInto(prefixlessStart, nfaFragment.start, nfaFragment.accepts);
        } else {
            entry = new RegexEntry<>(value, parser.getGroupCount(), ruleCount++);
            prefixlessStart.addEpsilon(nfaFragment.start);
        }

        for (final NFAState<T> as : nfaFragment.accepts) {
            as.accepting.add(entry);
        }

        totalStates += newStates;
    }

    private void attachToSharedHead(final SharedHead head, final NFAFragment<T> remainder,
                                    final NFACompiler<T> compiler) {
        final NFAState<T> exit = sharedHeadExits.computeIfAbsent(head.key(), key -> {
            final NFAFragment<T> loop = compiler.compileSequence(List.of(head.symbol()));
            final NFAState<T> exitState = new NFAState<>();
            // The loop's accepting states already have their loop-back transitions, so leaving the loop has the
            // lower priority: the loop is greedy, like the loop of each pattern on its own.
            for (final NFAState<T> accept : loop.accepts) {
                accept.addEpsilon(exitState);
            }
            prefixlessStart.addEpsilon(loop.start);
            return exitState;
        });

        final NFAState<T> start = remainder.start;
        // Unlike the shared start state, the exit state is reached at different positions, so the remainder's
        // start state can only be merged into it if the state has no group markers. It must not be accepting
        // either: the exit state is reached after non-empty input, where the pattern must still match.
        if (start.groupStarts.isEmpty() && start.groupEnds.isEmpty() && !remainder.accepts.contains(start)
                && isMergeable(start)) {
            mergeInto(exit, start, remainder.accepts);
        } else {
            exit.addEpsilon(start);
        }
    }

    /**
     * Adds the transitions of a pattern's start state (source) to a state that patterns share (target), so that
     * the target also does what the source did.
     * <p>
     * A literal transition to a single state that has no group markers and doesn't accept is added through a trie
     * node instead: a state without markers that the target reaches by that character, shared by all patterns that
     * continue with that character, which then takes the transitions of that state in the same way. Threads reach a
     * trie node only from its parent, so all threads in a trie share their captures. As each pattern contributes at
     * most one state to a trie node, and in its own order, priorities within a pattern stay the same.
     * </p>
     * <p>
     * Only transitions are copied. If other states lead to a merged state, they still do, and the merged state
     * keeps working for them.
     * </p>
     *
     * @param target The shared state
     * @param source The pattern's start state
     * @param accepts The pattern's accepting states
     */
    private void mergeInto(final NFAState<T> target, final NFAState<T> source, final Set<NFAState<T>> accepts) {
        // iterative, as literal prefixes can be long
        final Deque<NFAState<T>[]> work = new ArrayDeque<>();
        work.add(pair(target, source));
        while (!work.isEmpty()) {
            final NFAState<T>[] next = work.poll();
            final NFAState<T> to = next[0];
            final NFAState<T> from = next[1];

            to.epsilonTransitions.addAll(from.epsilonTransitions);
            from.charTransitions.forEach((c, targets) -> {
                final NFAState<T> shareable = shareStates && targets.size() == 1
                        ? shareableState(targets.iterator().next(), accepts) : null;
                if (shareable != null) {
                    work.add(pair(trieChild(to, c), shareable));
                } else {
                    to.addCharTransitions(c, targets);
                }
            });
            from.charClassTransitions.forEach(to::addCharClassTransition);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> NFAState<T>[] pair(final NFAState<T> target, final NFAState<T> source) {
        return new NFAState[] {target, source};
    }

    private NFAState<T> trieChild(final NFAState<T> parent, final char c) {
        final Map<Character, NFAState<T>> children = trieChildren.computeIfAbsent(parent, k -> new HashMap<>());
        NFAState<T> child = children.get(c);
        if (child == null) {
            child = new NFAState<>();
            children.put(c, child);
            parent.addCharTransition(c, child);
        }
        return child;
    }

    /**
     * @return The state that a trie node can stand for when it is reached instead of the given state: the state
     * itself, or - skipping states that only lead on to a single other state - a state further on. Null if the
     * state has group markers or accepts.
     */
    private static <T> NFAState<T> shareableState(final NFAState<T> state, final Set<NFAState<T>> accepts) {
        if (!isPlain(state, accepts)) {
            return null;
        }
        final Set<NFAState<T>> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        NFAState<T> current = state;
        while (current.charTransitions.isEmpty() && current.charClassTransitions.isEmpty()
                && current.epsilonTransitions.size() == 1 && seen.add(current)) {
            final NFAState<T> next = current.epsilonTransitions.iterator().next();
            if (!isPlain(next, accepts)) {
                break;
            }
            current = next;
        }
        return current;
    }

    private static <T> boolean isPlain(final NFAState<T> state, final Set<NFAState<T>> accepts) {
        return state.groupStarts.isEmpty() && state.groupEnds.isEmpty() && !accepts.contains(state);
    }

    /**
     * A leading loop that patterns can share: {@code C*} or {@code C+} for a character class C (including {@code .}
     * and {@code \d}), possibly as the only content of a capture group without quantifier. Patterns share the loop
     * if they have the same key, which includes the characters of the class and the group number.
     *
     * @param key The key
     * @param symbol The loop symbol, including the group, if any
     * @param states The number of NFA states of the shared loop, including its exit state
     */
    private record SharedHead(String key, Symbol symbol, long states) {

        static SharedHead of(final List<Symbol> ast) {
            if (ast.isEmpty()) {
                return null;
            }
            final Symbol first = ast.getFirst();
            final String loopKey = classLoopKey(first);
            if (loopKey != null) {
                return new SharedHead(loopKey, first, NFACompiler.estimateStates(List.of(first), Long.MAX_VALUE) + 1);
            }
            if (first instanceof Symbol.GroupSymbol group && group.getMinOccur() == 1 && group.getMaxOccur() == 1
                    && group.getChildren().size() == 1) {
                final String innerKey = classLoopKey(group.getChildren().getFirst());
                if (innerKey != null) {
                    return new SharedHead(group.getGroupIndex() + "(" + innerKey + ")", first,
                            NFACompiler.estimateStates(List.of(first), Long.MAX_VALUE) + 1);
                }
            }
            return null;
        }

        private static String classLoopKey(final Symbol symbol) {
            if (symbol instanceof Symbol.CharClassSymbol charClass && symbol.getMaxOccur() == Integer.MAX_VALUE) {
                return switch (symbol.getMinOccur()) {
                    case 0 -> charClass.getKey() + "*";
                    case 1 -> charClass.getKey() + "+";
                    default -> null;
                };
            }
            return null;
        }
    }

    /**
     * @return The number of NFA states of all patterns added so far, as counted against
     *         {@link RegexLimits#maxStatesTotal()}
     */
    public long getTotalStates() {
        return totalStates;
    }

    private long checkedEstimate(final List<Symbol> ast, final String pattern) {
        final long states = NFACompiler.estimateStates(ast, limits.maxStatesPerPattern());
        if (states > limits.maxStatesPerPattern()) {
            throw new RegexLimitExceededException(RegexLimits.Limit.MAX_STATES_PER_PATTERN,
                    limits.maxStatesPerPattern(),
                    "Pattern '" + pattern + "' compiles to more than " + limits.maxStatesPerPattern()
                            + " NFA states (" + RegexLimits.Limit.MAX_STATES_PER_PATTERN.getSettingName() + "="
                            + limits.maxStatesPerPattern() + ")");
        }
        return states;
    }

    static <T> boolean isMergeable(final NFAState<T> state) {
        final Queue<NFAState<T>> queue = new ArrayDeque<>();
        final Set<NFAState<T>> seen = new HashSet<>();
        queue.add(state);

        while (!queue.isEmpty()) {

            final NFAState<T> current = queue.poll();

            for (final NFAState<T> next: current.epsilonTransitions) {
                if (next == state) {
                    return false;
                }
                if (!seen.contains(next)) {
                    seen.add(next);
                    queue.add(next);
                }
            }

            for (final var list: current.charTransitions.values()) {
                for (final NFAState<T> next: list) {
                    if (next == state) {
                        return false;
                    }
                    if (!seen.contains(next)) {
                        seen.add(next);
                        queue.add(next);
                    }
                }
            }

            for (final CharClassTransition<T> t: current.charClassTransitions) {
                final NFAState<T> next = t.target();
                if (next == state) {
                    return false;
                }
                if (!seen.contains(next)) {
                    seen.add(next);
                    queue.add(next);
                }
            }
        }

        return true;
    }

    public Set<MatchResult<T>> getAll(final CharSequence input) {
        return matcher.matchAll(prefixlessStart, input, 0);
    }

    /**
     * Finds all patterns that match the whole input, charging the work to a budget.
     *
     * @param input The input
     * @param budget The budget
     * @return The matches
     * @throws RegexLimitExceededException if the budget runs out or the active-state set grows too large
     */
    public Set<MatchResult<T>> getAll(final CharSequence input, final MatchBudget budget) {
        return matcher.matchAll(prefixlessStart, input, 0, budget);
    }

    /**
     * Finds all patterns that match the prefixes of the input that end at the given positions, in one pass over
     * the input. The result for {@code ends[i]} equals {@code getAll(input.subSequence(0, ends[i]), budget)}.
     *
     * @param input The input
     * @param ends The end positions of the prefixes, in ascending order
     * @param budget The budget
     * @return One set of matches per end position, in the order of {@code ends}
     * @throws RegexLimitExceededException if the budget runs out or the active-state set grows too large
     */
    public List<Set<MatchResult<T>>> getAllPrefixes(final CharSequence input, final int[] ends,
                                                    final MatchBudget budget) {
        return matcher.matchPrefixes(prefixlessStart, input, ends, budget);
    }

}
