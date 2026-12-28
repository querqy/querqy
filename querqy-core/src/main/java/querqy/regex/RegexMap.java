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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;

public class RegexMap<T> {

    protected record Prefix<T>(NFAState<T> state, int nextGroupIndex) {}

    protected Map<String, Prefix<T>> prefixes = new HashMap<>();
    protected Map<String, NFASuffix<T>> suffixes = new HashMap<>();

    protected NFAState<T> prefixlessStart = new NFAState<>();
    protected final NFAMatcher<T> matcher = new NFAMatcher<>();

    protected final RegexLimits limits;
    private long totalStates = 0L;

    public RegexMap() {
        this(RegexLimits.DEFAULTS);
    }

    public RegexMap(final RegexLimits limits) {
        this.limits = Objects.requireNonNull(limits, "limits must not be null");
    }

    public void put(final String pattern, T value) {
        put(pattern, value, null, null);
    }

    /**
     * Adds a pattern.
     *
     * @param patternString The pattern
     * @param value The value to return for inputs that match the pattern
     * @param prefix An optional prefix pattern, or null
     * @param suffix An optional suffix pattern, or null
     * @throws IllegalArgumentException if a pattern is invalid
     * @throws RegexLimitExceededException if a pattern exceeds one of the {@link RegexLimits}. Nothing is added
     *                                     in this case.
     */
    public void put(final String patternString, T value, final String prefix, final String suffix) {

        final RegexParser parser = new RegexParser(limits);

        // Parse and size-check everything before compiling anything, so that a rejected pattern leaves no trace
        // and never allocates its NFA.
        final Prefix<T> existingPrefix = prefix == null ? null : prefixes.get(prefix);
        final List<Symbol> prefixAst;
        final int nextGroupIndex;
        long newStates = 0L;

        if (prefix == null) {
            prefixAst = null;
            nextGroupIndex = 1;
        } else if (existingPrefix != null) {
            prefixAst = null;
            nextGroupIndex = existingPrefix.nextGroupIndex();
        } else {
            prefixAst = parser.parse(prefix);
            nextGroupIndex = parser.getGroupCount() + 1;
            newStates += checkedEstimate(prefixAst, prefix);
        }

        final List<Symbol> suffixAst;
        final int suffixGroupCount;
        if (suffix != null && !suffixes.containsKey(suffix)) {
            final RegexParser suffixParser = new RegexParser(limits);
            suffixAst = suffixParser.parse(suffix);
            suffixGroupCount = suffixParser.getGroupCount();
            newStates += checkedEstimate(suffixAst, suffix);
        } else {
            suffixAst = null;
            suffixGroupCount = 0;
        }

        final List<Symbol> ast = parser.parse(patternString, nextGroupIndex);
        newStates += checkedEstimate(ast, patternString);

        if (totalStates + newStates > limits.maxStatesTotal()) {
            throw new RegexLimitExceededException(RegexLimits.Limit.MAX_STATES_TOTAL, limits.maxStatesTotal(),
                    "Pattern '" + patternString + "' would raise the total number of NFA states to "
                            + (totalStates + newStates) + ", which is more than "
                            + RegexLimits.Limit.MAX_STATES_TOTAL.getSettingName() + "=" + limits.maxStatesTotal());
        }

        final NFAState<T> start;
        if (prefix == null) {
            start = prefixlessStart;
        } else if (existingPrefix != null) {
            start = existingPrefix.state;
        } else {
            final NFACompiler<T> compiler = new NFACompiler<>();
            final NFAFragment<T> fragment = compiler.compileSequence(prefixAst);
            prefixlessStart.addEpsilon(fragment.start);

            final Prefix<T> compiledPrefix;
            if (fragment.accepts.size() == 1) {
                compiledPrefix = new Prefix<>(fragment.accepts.iterator().next(), nextGroupIndex);
            } else {
                final NFAState<T> endOfPrefix = new NFAState<>();
                newStates++;
                for (final NFAState<T> accept: fragment.accepts) {
                    accept.addEpsilon(endOfPrefix);
                }
                compiledPrefix = new Prefix<>(endOfPrefix, nextGroupIndex);
            }

            prefixes.put(prefix, compiledPrefix);
            start = compiledPrefix.state;
        }

        final NFACompiler<T> compiler = new NFACompiler<>();
        final NFAFragment<T> nfaFragment = compiler.compileSequence(ast);

        if (isMergeable(nfaFragment.start)) {
            nfaFragment.start.groupStarts.forEach(start::addGroupStart);
            nfaFragment.start.groupEnds.forEach(start::addGroupEnd);
            start.epsilonTransitions.addAll(nfaFragment.start.epsilonTransitions);
            nfaFragment.start.charTransitions.forEach(start::addCharTransitions);
            nfaFragment.start.charClassTransitions.forEach(start::addCharClassTransition);
        } else {
            start.addEpsilon(nfaFragment.start);
        }

        if (suffix != null) {
            final NFASuffix<T> nfaSuffix = suffixAst != null
                    ? compileSuffix(suffix, suffixAst, suffixGroupCount)
                    : suffixes.get(suffix);
            final NFAState.SuffixTransition<T> suffixTransition = new NFAState.SuffixTransition<>(nfaSuffix,
                    Set.of(new RegexEntry<>(value, nfaSuffix.suffixGroupCount() + parser.getGroupCount())),
                    parser.getGroupCount());
            for (final NFAState<T> as: nfaFragment.accepts) {
                as.addSuffixTransition(suffixTransition);
            }
        } else {
            // FIXME: we might miss the following if there was only one state in the fragment and it got merged
            for (final NFAState<T> as : nfaFragment.accepts) {
                as.accepting.add(new RegexEntry<>(value, parser.getGroupCount()));
            }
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

    private NFASuffix<T> compileSuffix(final String suffixPattern, final List<Symbol> ast, final int groupCount) {
        final NFACompiler<T> compiler = new NFACompiler<>();
        final NFAFragment<T> nfaFragment = compiler.compileSequence(ast);
        final NFASuffix<T> suffix = new NFASuffix<>(nfaFragment.start, groupCount);
        suffixes.put(suffixPattern, suffix);
        return suffix;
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
