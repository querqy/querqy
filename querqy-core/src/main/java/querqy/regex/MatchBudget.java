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

import querqy.regex.RegexLimits.Limit;

/**
 * Bounds the work of matching one input. A budget is mutable and must only be used by one thread. Create one
 * per input, for example per query.
 */
public final class MatchBudget {

    private final int maxActiveStates;
    private final long maxWork;
    private long remainingWork;
    private int peakActiveStates = 0;

    public MatchBudget(final int maxActiveStates, final long maxWork) {
        this.maxActiveStates = maxActiveStates;
        this.maxWork = maxWork;
        this.remainingWork = maxWork;
    }

    public MatchBudget(final RegexLimits limits) {
        this(limits.maxActiveStates(), limits.maxMatchWork());
    }

    /**
     * @return A budget that never runs out
     */
    public static MatchBudget unlimited() {
        return new MatchBudget(Integer.MAX_VALUE, Long.MAX_VALUE);
    }

    /**
     * Charges one unit of work.
     *
     * @throws RegexLimitExceededException if the budget has run out
     */
    void charge() {
        if (--remainingWork < 0) {
            throw new RegexLimitExceededException(Limit.MAX_MATCH_WORK, maxWork);
        }
    }

    /**
     * @param size The current size of an active-state set
     * @throws RegexLimitExceededException if the size exceeds the maximum number of active states
     */
    void checkActiveStates(final int size) {
        if (size > peakActiveStates) {
            peakActiveStates = size;
        }
        if (size > maxActiveStates) {
            throw new RegexLimitExceededException(Limit.MAX_ACTIVE_STATES, maxActiveStates);
        }
    }

    /**
     * @return The work used so far
     */
    public long getUsedWork() {
        return maxWork - Math.max(remainingWork, 0L);
    }

    /**
     * @return The largest active-state set seen so far
     */
    public int getPeakActiveStates() {
        return peakActiveStates;
    }
}
