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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;

public class RegexReplaceRewriterRulesParser {

    protected static final String LINE_FORMAT_ERROR = "Invalid line format. Required: <regex> => <replacement>";
    protected static final String OPERATOR = "=>";

    private final InputStreamReader inputStreamReader;
    private final boolean ignoreCase;
    private final RegexLimits limits;


    public RegexReplaceRewriterRulesParser(final InputStreamReader inputStreamReader, final boolean ignoreCase) {
        this(inputStreamReader, ignoreCase, RegexLimits.DEFAULTS);
    }

    public RegexReplaceRewriterRulesParser(final InputStreamReader inputStreamReader, final boolean ignoreCase,
                                           final RegexLimits limits) {
        this.inputStreamReader = inputStreamReader;
        this.ignoreCase = ignoreCase;
        this.limits = limits;
    }

    /**
     * Parses the rules.
     *
     * @return The rules
     * @throws IOException if a rule is invalid, including rules that exceed one of the {@link RegexLimits}
     */
    public RegexReplacing parserConfig() throws IOException {

        // Info logging is passed per call to RegexReplacing.replace(CharSequence, List)
        final RegexReplacing replacing = new RegexReplacing(ignoreCase, null, limits);

        try (final BufferedReader bufferedReader = new BufferedReader(inputStreamReader)) {

            String line;
            while ((line = bufferedReader.readLine()) != null) {

                line = line.trim();
                int commentPos = line.indexOf("#");
                if (line.isEmpty() || (commentPos == 0)) {
                    continue;
                }

                if (commentPos > -1) {
                    line = line.substring(0, commentPos).trim();
                }

                final String[] parts = line.split(OPERATOR);
                throwIfTrue((parts.length != 2), LINE_FORMAT_ERROR, line);

                final String pattern = parts[0].trim();
                throwIfTrue(pattern.isEmpty(), LINE_FORMAT_ERROR, line);

                try {
                    replacing.put(pattern, parts[1].trim());
                } catch (final IllegalArgumentException e) {
                    throw new IOException(e.getMessage() + " Found: " + line, e);
                }

            }

        }

        return replacing;

    }


    private static void throwIfTrue(final boolean bool, final String message, final String line) throws IOException {
        if (bool) {
            throw new IOException(message + " Found: " + line);
        }
    }
}
