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
package querqy.rewriter.regexreplace;

import querqy.LowerCaseCharSequence;
import querqy.regex.MatchResult;
import querqy.regex.MatchResult.GroupMatch;
import querqy.regex.MatchBudget;
import querqy.regex.RegexLimitExceededException;
import querqy.regex.RegexLimits;
import querqy.regex.RegexLimits.Limit;
import querqy.regex.RegexMap;
import querqy.rewrite.logging.ActionLog;
import querqy.rewrite.logging.InstructionLog;
import querqy.rewrite.logging.MatchLog;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;

public class RegexReplacing {

    static final Comparator<MatchResult<Replacement>> WEIGHT_COMPARATOR = (m1, m2) -> {

        if (m1 == m2) return 0;

        final Replacement replacement1 = m1.value();
        final Replacement replacement2 = m2.value();

        int comp = Float.compare(replacement2.weight, replacement1.weight);
        if (comp == 0) {

            int len1 = replacement1.symbols.size();
            int len2 = replacement2.symbols.size();

            comp = len2 - len1; // length of symbols first

            for (int i = 0, len = Math.min(len1, len2); (i < len) && (comp == 0); i++) {
                final Replacement.Symbol symbol1 = replacement1.symbols.get(i);
                final Replacement.Symbol symbol2 = replacement2.symbols.get(i);
                comp = switch (symbol1) {
                    case Replacement.CharSeq cs1 -> switch (symbol2) {
                            case Replacement.CharSeq cs2 -> cs2.value().length() - cs1.value().length();
                            case Replacement.Placeholder ignored -> -1;
                        };
                    case Replacement.Placeholder ps1 -> switch (symbol2) {
                        case Replacement.CharSeq ignored -> 1;
                        case Replacement.Placeholder ps2 -> Integer.compare(ps1.index(), ps2.index());
                    };
                };

            }
        }
        return comp;
    };

    public record ReplacementResult(CharSequence input, String replacement) {};

    /**
     * The limits. Among them:
     * <ul>
     *     <li>{@link RegexLimits#maxReplacementDepth()} caps how deeply {@link #replace(CharSequence)} may recurse
     *     into the prefix/suffix surrounding a match. Without this, a query containing many regex-matchable
     *     segments could recurse until the thread's stack overflows. No legitimate query comes anywhere near this
     *     many replaceable segments.</li>
     *     <li>{@link RegexLimits#maxMatchSpanTokens()} caps how many whitespace-separated tokens a single pattern
     *     match may span when searching for matches anywhere in the input (see
     *     {@link #findAllMatches(CharSequence, MatchBudget, LimitHits)}). No realistic regexreplace rule needs to
     *     match more than this many consecutive tokens.</li>
     * </ul>
     */
    private final RegexLimits limits;
    private final RegexMap<Replacement> regexMap;
    private final boolean ignoreCase;
    private final List<ActionLog> actionLogs;
    private final EnumMap<Limit, LongAdder> limitHitCounts = new EnumMap<>(Limit.class);
    private int addCount = 0;

    public RegexReplacing(final boolean ignoreCase, final List<ActionLog> actionLogs) {
        this(ignoreCase, actionLogs, RegexLimits.DEFAULTS);
    }

    /**
     * @param ignoreCase Whether to match case-insensitively
     * @param actionLogs If not null, {@link #replace(CharSequence)} adds info logging entries to this list. Prefer
     *                   {@link #replace(CharSequence, List)} with a list per call, as this list is shared by all
     *                   calls.
     * @param limits The resource limits
     */
    public RegexReplacing(final boolean ignoreCase, final List<ActionLog> actionLogs, final RegexLimits limits) {
        this.ignoreCase = ignoreCase;
        this.actionLogs = actionLogs;
        this.limits = limits;
        this.regexMap = new RegexMap<>(limits);
        for (final Limit limit: Limit.values()) {
            limitHitCounts.put(limit, new LongAdder());
        }
    }

    public RegexReplacing() {
        this(true, null);
    }

    public void put(final String pattern, final String replacement) {
        final String replacementString = ignoreCase ? replacement.trim().toLowerCase() : replacement.trim();
        regexMap.put("(" + pattern + ")", Replacement.build(replacementString, addCount++));
    }

    public Optional<ReplacementResult> replace(final CharSequence input) {
        return replace(input, actionLogs);
    }

    /**
     * Applies the best matching replacements to the input.
     * <p>
     * Matching is bounded by the {@link RegexLimits}. If a limit is hit and {@link RegexLimits#onLimit()} is
     * {@link RegexLimits.OnLimit#SKIP}, the hit is counted and logged, and no replacement is applied, except that
     * a candidate longer than {@link RegexLimits#maxCandidateLength()} is just not matched. Under
     * {@link RegexLimits.OnLimit#FAIL}, a {@link RegexLimitExceededException} is thrown.
     * </p>
     *
     * @param input The input
     * @param actionLogs Info logging entries are added to this list. Can be null.
     * @return The result, or empty if no replacement was applied
     * @throws RegexLimitExceededException if a limit was hit and {@link RegexLimits#onLimit()} is
     *                                     {@link RegexLimits.OnLimit#FAIL}
     */
    public Optional<ReplacementResult> replace(final CharSequence input, final List<ActionLog> actionLogs) {
        final CharSequence inputSeq = ignoreCase ? new LowerCaseCharSequence(input) : input;
        final LimitHits limitHits = new LimitHits(actionLogs);
        final List<PositionedMatch> sortedMatches;
        try {
            sortedMatches = computeSortedMatches(inputSeq, new MatchBudget(limits), limitHits);
        } catch (final RegexLimitExceededException e) {
            limitHits.record(e.getLimit());
            if (limits.onLimit() == RegexLimits.OnLimit.FAIL) {
                throw e;
            }
            return Optional.empty();
        }
        return replace(inputSeq, 0, 0, sortedMatches, actionLogs);
    }

    /**
     * @return The number of times a limit was hit while matching, over all limits
     */
    public long getLimitHitCount() {
        long sum = 0L;
        for (final LongAdder adder: limitHitCounts.values()) {
            sum += adder.sum();
        }
        return sum;
    }

    /**
     * @param limit The limit
     * @return The number of times the given limit was hit while matching
     */
    public long getLimitHitCount(final Limit limit) {
        return limitHitCounts.get(limit).sum();
    }

    public RegexLimits getLimits() {
        return limits;
    }

    /**
     * Records limit hits for one {@link #replace(CharSequence, List)} call, at most once per limit.
     */
    private final class LimitHits {

        private final List<ActionLog> actionLogs;
        private final EnumMap<Limit, Boolean> recorded = new EnumMap<>(Limit.class);

        LimitHits(final List<ActionLog> actionLogs) {
            this.actionLogs = actionLogs;
        }

        void record(final Limit limit) {
            if (recorded.put(limit, Boolean.TRUE) != null) {
                return;
            }
            limitHitCounts.get(limit).increment();
            if (actionLogs != null) {
                final long value = limits.valueOf(limit);
                actionLogs.add(
                        ActionLog.builder()
                                .message(String.format("regex_replace limit exceeded: %s=%d",
                                        limit.getSettingName(), value))
                                .instructions(List.of(
                                        InstructionLog.builder()
                                                .type("limit_exceeded")
                                                .value(limit.getSettingName())
                                                .build()
                                ))
                                .build()
                );
            }
        }
    }

    /**
     * Recursive core of {@link #replace(CharSequence)}. {@code originOffset} is the position, in
     * the coordinates of the original top-level input that {@code sortedMatches} was computed
     * from, that corresponds to position 0 of {@code input} - i.e. {@code input} is understood as
     * the window {@code [originOffset, originOffset + input.length())} of that original input.
     * This lets every recursive call reuse the single, already-computed {@code sortedMatches}
     * (via {@link #matchesInWindow(List, int, int)}) instead of re-scanning its own substring.
     */
    private Optional<ReplacementResult> replace(final CharSequence input, final int depth, final int originOffset,
                                                final List<PositionedMatch> sortedMatches,
                                                final List<ActionLog> actionLogs) {
        if (depth >= limits.maxReplacementDepth()) {
            return Optional.empty();
        }

        final Set<MatchResult<Replacement>> all = matchesInWindow(sortedMatches, originOffset, input.length());
        if (all.isEmpty()) {
            return Optional.empty();
        }

        return Optional.of(applyReplacement(Collections.min(all, WEIGHT_COMPARATOR), input, depth, originOffset,
                sortedMatches, actionLogs));

    }

    /**
     * Finds every pattern match anywhere in {@code input}, aligned to whitespace token boundaries
     * on both ends.
     * <p>
     * Patterns are registered as plain (unwrapped) regexes (see {@link #put(String, String)}), so
     * {@link RegexMap} only reports a match when a pattern consumes a candidate {@code CharSequence}
     * <em>exactly</em>. To find matches anywhere in a longer input, this tokenizes the input once and tries each
     * pattern against growing, token-aligned candidate substrings: for every token start position, it tries the
     * substring ending at each subsequent token boundary (up to {@link RegexLimits#maxMatchSpanTokens()} tokens
     * ahead), keeping whatever matches. All candidates from one start position share their prefix, so they are
     * matched in a single pass ({@link RegexMap#getAllPrefixes(CharSequence, int[], MatchBudget)}). Positions in
     * the resulting {@link MatchResult}s are shifted back to be relative to the original {@code input}.
     * <p>
     * Candidates longer than {@link RegexLimits#maxCandidateLength()} are not matched. This is recorded as a limit
     * hit, and under {@link RegexLimits.OnLimit#FAIL} it throws.
     * </p>
     */
    private Set<MatchResult<Replacement>> findAllMatches(final CharSequence input, final MatchBudget budget,
                                                         final LimitHits limitHits) {
        final List<int[]> tokens = tokenize(input);
        final Set<MatchResult<Replacement>> results = new HashSet<>();
        final int[] ends = new int[limits.maxMatchSpanTokens()];

        for (int startIdx = 0; startIdx < tokens.size(); startIdx++) {
            final int startOffset = tokens.get(startIdx)[0];
            final int maxEndIdx = Math.min(tokens.size(), startIdx + limits.maxMatchSpanTokens());

            int endCount = 0;
            for (int endIdx = startIdx; endIdx < maxEndIdx; endIdx++) {
                final int candidateLength = tokens.get(endIdx)[1] - startOffset;
                if (candidateLength > limits.maxCandidateLength()) {
                    if (limits.onLimit() == RegexLimits.OnLimit.FAIL) {
                        throw new RegexLimitExceededException(Limit.MAX_CANDIDATE_LENGTH,
                                limits.maxCandidateLength());
                    }
                    limitHits.record(Limit.MAX_CANDIDATE_LENGTH);
                    break; // longer candidates from this start can only be longer
                }
                ends[endCount++] = candidateLength;
            }
            if (endCount == 0) {
                continue;
            }

            final CharSequence window = input.subSequence(startOffset, startOffset + ends[endCount - 1]);
            for (final Set<MatchResult<Replacement>> matches : regexMap.getAllPrefixes(window,
                    Arrays.copyOf(ends, endCount), budget)) {
                for (final MatchResult<Replacement> matchResult : matches) {
                    results.add(shiftPositions(matchResult, startOffset));
                }
            }
        }

        return results;
    }

    /**
     * Splits {@code input} into the [start, end) offsets of its maximal runs of non-space
     * characters, treating one or more consecutive spaces as a single separator.
     */
    private static List<int[]> tokenize(final CharSequence input) {
        final List<int[]> tokens = new ArrayList<>();
        final int len = input.length();
        int i = 0;
        while (i < len) {
            while (i < len && input.charAt(i) == ' ') {
                i++;
            }
            if (i >= len) {
                break;
            }
            final int start = i;
            while (i < len && input.charAt(i) != ' ') {
                i++;
            }
            tokens.add(new int[] {start, i});
        }
        return tokens;
    }

    private static MatchResult<Replacement> shiftPositions(final MatchResult<Replacement> matchResult,
                                                            final int offset) {
        if (offset == 0) {
            return matchResult;
        }
        final Map<Integer, GroupMatch> shifted = new HashMap<>();
        for (final Map.Entry<Integer, GroupMatch> entry : matchResult.groups().entrySet()) {
            final GroupMatch groupMatch = entry.getValue();
            shifted.put(entry.getKey(), new GroupMatch(groupMatch.match(), groupMatch.position() + offset));
        }
        return new MatchResult<>(matchResult.value(), shifted);
    }

    /**
     * A match found by {@link #findAllMatches(CharSequence, MatchBudget, LimitHits)}, indexed by its overall [start, end)
     * span (the pattern's own outer wrapping group - raw group 1, before
     * {@link #adjustGroupIndexes(Map)} is applied) so it can be located by position without
     * re-matching.
     */
    private record PositionedMatch(int start, int end, MatchResult<Replacement> matchResult) {}

    /**
     * Computes every match in {@code input} once and indexes it by position, sorted by start, so
     * that {@link #matchesInWindow(List, int, int)} can look up matches for any sub-range of
     * {@code input} without re-running {@link #findAllMatches(CharSequence, MatchBudget, LimitHits)}.
     */
    private List<PositionedMatch> computeSortedMatches(final CharSequence input, final MatchBudget budget,
                                                       final LimitHits limitHits) {
        final Set<MatchResult<Replacement>> all = findAllMatches(input, budget, limitHits);
        final List<PositionedMatch> positioned = new ArrayList<>(all.size());
        for (final MatchResult<Replacement> matchResult : all) {
            final GroupMatch whole = matchResult.groups().get(1);
            final int start = whole.position();
            positioned.add(new PositionedMatch(start, start + whole.match().length(), matchResult));
        }
        positioned.sort(Comparator.comparingInt(PositionedMatch::start));
        return positioned;
    }

    /**
     * Returns every match in {@code sortedMatches} that lies entirely within the window
     * {@code [originOffset, originOffset + windowLength)}, with positions shifted to be relative
     * to the window's own start (i.e. as if freshly computed by {@link #findAllMatches} on that
     * window alone). A match that starts inside the window but extends past its end is excluded -
     * it belongs to a sibling window (e.g. a longer pattern spanning past a split point chosen by
     * an ancestor call), not this one.
     */
    private static Set<MatchResult<Replacement>> matchesInWindow(final List<PositionedMatch> sortedMatches,
                                                                  final int originOffset, final int windowLength) {
        final int windowEnd = originOffset + windowLength;
        final Set<MatchResult<Replacement>> result = new HashSet<>();

        for (int idx = lowerBound(sortedMatches, originOffset); idx < sortedMatches.size(); idx++) {
            final PositionedMatch positioned = sortedMatches.get(idx);
            if (positioned.start() >= windowEnd) {
                break;
            }
            if (positioned.end() <= windowEnd) {
                result.add(shiftPositions(positioned.matchResult(), -originOffset));
            }
        }

        return result;
    }

    /** Returns the index of the first entry in {@code sortedMatches} with start >= target. */
    private static int lowerBound(final List<PositionedMatch> sortedMatches, final int target) {
        int lo = 0;
        int hi = sortedMatches.size();
        while (lo < hi) {
            final int mid = (lo + hi) >>> 1;
            if (sortedMatches.get(mid).start() < target) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /** Counts leading characters with code point &lt;= ' ', matching {@link String#trim()}. */
    private static int countLeadingWhitespace(final String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) <= ' ') {
            i++;
        }
        return i;
    }

    static Map<Integer, GroupMatch> adjustGroupIndexes(final Map<Integer, GroupMatch> groups) {
        final Map<Integer, GroupMatch> result = new HashMap<>();
        for (final Map.Entry<Integer, GroupMatch> entry: groups.entrySet()) {
            result.put(entry.getKey() - 1, entry.getValue());
        }
        return result;
    }

    protected ReplacementResult applyReplacement(final MatchResult<Replacement> matchResult, final CharSequence input) {
        return applyReplacement(matchResult, input, 0, 0,
                computeSortedMatches(input, MatchBudget.unlimited(), new LimitHits(actionLogs)), actionLogs);
    }

    private ReplacementResult applyReplacement(final MatchResult<Replacement> matchResult, final CharSequence input,
                                               final int depth, final int originOffset,
                                               final List<PositionedMatch> sortedMatches,
                                               final List<ActionLog> actionLogs) {
        final Map<Integer, GroupMatch> groups = adjustGroupIndexes(matchResult.groups());
        final String replacement = matchResult.value().apply(groups);
        final GroupMatch groupMatch = groups.get(0);
        final String match = groupMatch.match().toString();

        String inputString = input.toString();

        int matchStart = groupMatch.position();
        String prefix;
        if (matchStart > 0) {
            final String rawPrefix = inputString.substring(0, matchStart);
            final int prefixOriginOffset = originOffset + countLeadingWhitespace(rawPrefix);
            prefix = rawPrefix.trim();
            if (!prefix.isEmpty()) {
                prefix = replace(prefix, depth + 1, prefixOriginOffset, sortedMatches, actionLogs)
                        .map(replacementResult -> replacementResult.replacement).orElse(prefix).trim();
            }
        } else {
            prefix = "";
        }

        String result = (prefix.isEmpty() ? "" : prefix + " ") + replacement;

        int matchEnd = matchStart + match.length() + 1; // incorporate whitespace
        if (matchEnd < input.length()) {
            String suffix = inputString.substring(matchEnd);
            result += " " + replace(suffix, depth + 1, originOffset + matchEnd, sortedMatches, actionLogs)
                    .map(replacementResult -> replacementResult.replacement).orElse(suffix);
        }

        if (actionLogs != null) {
            actionLogs.add(
                    ActionLog.builder()
                            .message(String.format("%s => %s", input, replacement))
                            .match(
                                    MatchLog.builder()
                                            .type(MatchLog.MatchType.REGEX)
                                            .term(match)
                                            .build()
                            )
                            .instructions(List.of(
                                    InstructionLog.builder()
                                            .type("replace")
                                            .value(replacement)
                                            .build()
                            ))
                            .build()
            );
        }

        return new ReplacementResult(input, result);

    }

}
