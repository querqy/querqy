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

import querqy.regex.RegexLimits;
import querqy.regex.RegexLimits.Limit;
import querqy.rewrite.QueryRewriter;
import querqy.rewrite.RewriterFactory;
import querqy.rewrite.SearchEngineRequestAdapter;

import java.io.IOException;
import java.io.InputStreamReader;

public class RegexReplaceRewriterFactory extends RewriterFactory {

    private final RegexReplacing replacing;

    public RegexReplaceRewriterFactory(final String rewriterId, final InputStreamReader reader,
                                       final boolean ignoreCase) throws IOException {
        this(rewriterId, reader, ignoreCase, RegexLimits.DEFAULTS);
    }

    /**
     * @param rewriterId The rewriter ID
     * @param reader The rules
     * @param ignoreCase Whether to match case-insensitively
     * @param limits The resource limits. Search engine integrations should take them from their own settings, not
     *               from the rewriter configuration.
     * @throws IOException if a rule is invalid, including rules that exceed one of the limits
     */
    public RegexReplaceRewriterFactory(final String rewriterId, final InputStreamReader reader,
                                       final boolean ignoreCase, final RegexLimits limits) throws IOException {
        super(rewriterId);

        this.replacing = new RegexReplaceRewriterRulesParser(reader, ignoreCase, limits).parserConfig();

    }

    /**
     * @return The number of times a limit was hit while matching queries, over all limits
     */
    public long getLimitHitCount() {
        return replacing.getLimitHitCount();
    }

    /**
     * @param limit The limit
     * @return The number of times the given limit was hit while matching queries
     */
    public long getLimitHitCount(final Limit limit) {
        return replacing.getLimitHitCount(limit);
    }

    @Override
    public QueryRewriter createRewriter(final SearchEngineRequestAdapter searchEngineRequestAdapter) {

        return new RegexReplaceRewriter(replacing);
    }
}
