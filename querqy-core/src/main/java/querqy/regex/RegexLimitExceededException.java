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
 * Thrown when a pattern or an input exceeds one of the {@link RegexLimits}.
 * <p>
 * This is an {@link IllegalArgumentException}, so that search engines report it as a client error.
 * </p>
 */
public class RegexLimitExceededException extends IllegalArgumentException {

    private final Limit limit;
    private final long limitValue;

    public RegexLimitExceededException(final Limit limit, final long limitValue, final String message) {
        super(message);
        this.limit = limit;
        this.limitValue = limitValue;
    }

    public RegexLimitExceededException(final Limit limit, final long limitValue) {
        this(limit, limitValue, "Regex limit exceeded: " + limit.getSettingName() + "=" + limitValue);
    }

    /**
     * @return The limit that was exceeded
     */
    public Limit getLimit() {
        return limit;
    }

    /**
     * @return The configured value of the limit that was exceeded
     */
    public long getLimitValue() {
        return limitValue;
    }
}
