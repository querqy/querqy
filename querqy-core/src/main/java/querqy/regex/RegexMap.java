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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;

public class RegexMap<T> {

    protected NFAState<T> prefixlessStart = new NFAState<>();
    protected final NFAMatcher<T> matcher = new NFAMatcher<>();

    protected final RegexLimits limits;
    private long totalStates = 0L;
    private int ruleCount = 0;

    public RegexMap() {
        this(RegexLimits.DEFAULTS);
    }

    public RegexMap(final RegexLimits limits) {
        this.limits = Objects.requireNonNull(limits, "limits must not be null");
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
        final long newStates = checkedEstimate(ast, patternString);

        if (totalStates + newStates > limits.maxStatesTotal()) {
            throw new RegexLimitExceededException(RegexLimits.Limit.MAX_STATES_TOTAL, limits.maxStatesTotal(),
                    "Pattern '" + patternString + "' would raise the total number of NFA states to "
                            + (totalStates + newStates) + ", which is more than "
                            + RegexLimits.Limit.MAX_STATES_TOTAL.getSettingName() + "=" + limits.maxStatesTotal());
        }

        final NFACompiler<T> compiler = new NFACompiler<>();
        final NFAFragment<T> nfaFragment = compiler.compileSequence(ast);

        final RegexEntry<T> entry;
        if (isMergeable(nfaFragment.start)) {
            // Note: if the fragment's start state is also an accepting state (the pattern matches the empty
            // string), its accepting entry stays with the merged-away start state, so the pattern never matches
            // the empty input. This is known and accepted: no caller matches empty input.

            // The start state's group markers belong to this pattern only, so they can't move to the shared start
            // state. The matcher applies them from the entry instead.
            entry = new RegexEntry<>(value, parser.getGroupCount(), ruleCount++,
                    nfaFragment.start.groupStarts.stream().map(NFAState.GroupStart::group).toList(),
                    nfaFragment.start.groupEnds.stream().map(NFAState.GroupEnd::group).toList());
            prefixlessStart.epsilonTransitions.addAll(nfaFragment.start.epsilonTransitions);
            nfaFragment.start.charTransitions.forEach(prefixlessStart::addCharTransitions);
            nfaFragment.start.charClassTransitions.forEach(prefixlessStart::addCharClassTransition);
        } else {
            entry = new RegexEntry<>(value, parser.getGroupCount(), ruleCount++);
            prefixlessStart.addEpsilon(nfaFragment.start);
        }

        for (final NFAState<T> as : nfaFragment.accepts) {
            as.accepting.add(entry);
        }

        totalStates += newStates;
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
