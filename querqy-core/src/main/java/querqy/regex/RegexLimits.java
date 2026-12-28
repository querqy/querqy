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

import java.util.Objects;

/**
 * Resource limits for compiling and matching regular expressions in {@link RegexMap} and for the
 * {@code regex_replace} rewriter.
 * <p>
 * Querqy defines the defaults ({@link #DEFAULTS}). Search engine integrations may override them, for example
 * from node settings. They are meant to protect the search engine from expensive rules and queries, so they
 * should not be configurable per rewriter.
 * </p>
 *
 * @param maxRepetition The largest {@code n} or {@code m} allowed in a bounded quantifier {@code {n}} / {@code {n,m}}
 * @param maxNestingDepth The maximum nesting depth of groups in a pattern
 * @param maxStatesPerPattern The maximum number of NFA states that a single pattern may compile to
 * @param maxStatesTotal The maximum number of NFA states of all patterns in one {@link RegexMap}
 * @param maxActiveStates The maximum size of the set of active states at any step of matching
 * @param maxMatchWork The maximum number of active-state steps that matching may take for one input
 * @param maxCandidateLength Candidate substrings longer than this are not matched
 * @param maxMatchSpanTokens The maximum number of whitespace-separated tokens that a single match may span
 * @param maxReplacementDepth The maximum recursion depth when applying replacements to one input
 * @param onLimit What happens when a match-time limit is hit
 */
public record RegexLimits(int maxRepetition, int maxNestingDepth, int maxStatesPerPattern, long maxStatesTotal,
                          int maxActiveStates, long maxMatchWork, int maxCandidateLength, int maxMatchSpanTokens,
                          int maxReplacementDepth, OnLimit onLimit) {

    /**
     * What happens when a limit is hit while matching.
     */
    public enum OnLimit {
        /**
         * Don't apply any replacement for this input, record the limit hit and carry on as if no rule had
         * matched. An over-long candidate substring is skipped on its own.
         */
        SKIP,
        /**
         * Throw a {@link RegexLimitExceededException}.
         */
        FAIL
    }

    /**
     * The limits, by name.
     */
    public enum Limit {
        MAX_REPETITION("max_repetition"),
        MAX_NESTING_DEPTH("max_nesting_depth"),
        MAX_STATES_PER_PATTERN("max_states_per_pattern"),
        MAX_STATES_TOTAL("max_states_total"),
        MAX_ACTIVE_STATES("max_active_states"),
        MAX_MATCH_WORK("max_match_work"),
        MAX_CANDIDATE_LENGTH("max_candidate_length");

        private final String settingName;

        Limit(final String settingName) {
            this.settingName = settingName;
        }

        /**
         * @return The limit's name in snake case, as search engine settings would use it.
         */
        public String getSettingName() {
            return settingName;
        }
    }

    public static final int DEFAULT_MAX_REPETITION = 1_000;
    public static final int DEFAULT_MAX_NESTING_DEPTH = 100;
    public static final int DEFAULT_MAX_STATES_PER_PATTERN = 10_000;
    public static final long DEFAULT_MAX_STATES_TOTAL = 250_000L;
    public static final int DEFAULT_MAX_ACTIVE_STATES = 10_000;
    public static final long DEFAULT_MAX_MATCH_WORK = 5_000_000L;
    public static final int DEFAULT_MAX_CANDIDATE_LENGTH = 1_024;
    public static final int DEFAULT_MAX_MATCH_SPAN_TOKENS = 32;
    public static final int DEFAULT_MAX_REPLACEMENT_DEPTH = 256;
    public static final OnLimit DEFAULT_ON_LIMIT = OnLimit.SKIP;

    public static final RegexLimits DEFAULTS = new RegexLimits(DEFAULT_MAX_REPETITION, DEFAULT_MAX_NESTING_DEPTH,
            DEFAULT_MAX_STATES_PER_PATTERN, DEFAULT_MAX_STATES_TOTAL, DEFAULT_MAX_ACTIVE_STATES,
            DEFAULT_MAX_MATCH_WORK, DEFAULT_MAX_CANDIDATE_LENGTH, DEFAULT_MAX_MATCH_SPAN_TOKENS,
            DEFAULT_MAX_REPLACEMENT_DEPTH, DEFAULT_ON_LIMIT);

    public RegexLimits {
        requirePositive(maxRepetition, "maxRepetition");
        requirePositive(maxNestingDepth, "maxNestingDepth");
        requirePositive(maxStatesPerPattern, "maxStatesPerPattern");
        requirePositive(maxStatesTotal, "maxStatesTotal");
        requirePositive(maxActiveStates, "maxActiveStates");
        requirePositive(maxMatchWork, "maxMatchWork");
        requirePositive(maxCandidateLength, "maxCandidateLength");
        requirePositive(maxMatchSpanTokens, "maxMatchSpanTokens");
        requirePositive(maxReplacementDepth, "maxReplacementDepth");
        Objects.requireNonNull(onLimit, "onLimit must not be null");
    }

    /**
     * @param limit The limit
     * @return The configured value of the given limit
     */
    public long valueOf(final Limit limit) {
        return switch (limit) {
            case MAX_REPETITION -> maxRepetition;
            case MAX_NESTING_DEPTH -> maxNestingDepth;
            case MAX_STATES_PER_PATTERN -> maxStatesPerPattern;
            case MAX_STATES_TOTAL -> maxStatesTotal;
            case MAX_ACTIVE_STATES -> maxActiveStates;
            case MAX_MATCH_WORK -> maxMatchWork;
            case MAX_CANDIDATE_LENGTH -> maxCandidateLength;
        };
    }

    public static Builder builder() {
        return new Builder(DEFAULTS);
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    private static void requirePositive(final long value, final String name) {
        if (value < 1) {
            throw new IllegalArgumentException(name + " must be >= 1, but was " + value);
        }
    }

    public static final class Builder {

        private int maxRepetition;
        private int maxNestingDepth;
        private int maxStatesPerPattern;
        private long maxStatesTotal;
        private int maxActiveStates;
        private long maxMatchWork;
        private int maxCandidateLength;
        private int maxMatchSpanTokens;
        private int maxReplacementDepth;
        private OnLimit onLimit;

        private Builder(final RegexLimits base) {
            this.maxRepetition = base.maxRepetition;
            this.maxNestingDepth = base.maxNestingDepth;
            this.maxStatesPerPattern = base.maxStatesPerPattern;
            this.maxStatesTotal = base.maxStatesTotal;
            this.maxActiveStates = base.maxActiveStates;
            this.maxMatchWork = base.maxMatchWork;
            this.maxCandidateLength = base.maxCandidateLength;
            this.maxMatchSpanTokens = base.maxMatchSpanTokens;
            this.maxReplacementDepth = base.maxReplacementDepth;
            this.onLimit = base.onLimit;
        }

        public Builder maxRepetition(final int maxRepetition) {
            this.maxRepetition = maxRepetition;
            return this;
        }

        public Builder maxNestingDepth(final int maxNestingDepth) {
            this.maxNestingDepth = maxNestingDepth;
            return this;
        }

        public Builder maxStatesPerPattern(final int maxStatesPerPattern) {
            this.maxStatesPerPattern = maxStatesPerPattern;
            return this;
        }

        public Builder maxStatesTotal(final long maxStatesTotal) {
            this.maxStatesTotal = maxStatesTotal;
            return this;
        }

        public Builder maxActiveStates(final int maxActiveStates) {
            this.maxActiveStates = maxActiveStates;
            return this;
        }

        public Builder maxMatchWork(final long maxMatchWork) {
            this.maxMatchWork = maxMatchWork;
            return this;
        }

        public Builder maxCandidateLength(final int maxCandidateLength) {
            this.maxCandidateLength = maxCandidateLength;
            return this;
        }

        public Builder maxMatchSpanTokens(final int maxMatchSpanTokens) {
            this.maxMatchSpanTokens = maxMatchSpanTokens;
            return this;
        }

        public Builder maxReplacementDepth(final int maxReplacementDepth) {
            this.maxReplacementDepth = maxReplacementDepth;
            return this;
        }

        public Builder onLimit(final OnLimit onLimit) {
            this.onLimit = onLimit;
            return this;
        }

        public RegexLimits build() {
            return new RegexLimits(maxRepetition, maxNestingDepth, maxStatesPerPattern, maxStatesTotal,
                    maxActiveStates, maxMatchWork, maxCandidateLength, maxMatchSpanTokens, maxReplacementDepth,
                    onLimit);
        }
    }
}
