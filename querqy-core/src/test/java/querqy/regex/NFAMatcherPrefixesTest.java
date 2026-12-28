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

import org.junit.Test;

import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

public class NFAMatcherPrefixesTest {

    private static final List<String> PATTERNS = List.of(
            "(a)", "(a b)", "(a b c)", "(ab ?([0-9]{1,2}) ?(pro|max)?)", "(.*b)", "((a|b)+ c)", "([a-c]+)",
            "(a (b|c)* a)", "((a*)(a*))", "(a?b? ?c)", "(x)");

    @Test
    public void testThatPrefixMatchingEqualsMatchingEachPrefix() {
        final RegexMap<String> map = new RegexMap<>();
        for (final String pattern : PATTERNS) {
            map.put(pattern, pattern);
        }

        final Random random = new Random(1234);
        final String[] tokens = {"a", "b", "c", "ab", "aa", "12", "pro", "max", "ab12", "bc", "x"};
        for (int i = 0; i < 2_000; i++) {
            final int tokenCount = 1 + random.nextInt(6);
            final StringBuilder sb = new StringBuilder();
            final int[] ends = new int[tokenCount];
            for (int t = 0; t < tokenCount; t++) {
                if (t > 0) sb.append(' ');
                sb.append(tokens[random.nextInt(tokens.length)]);
                ends[t] = sb.length();
            }
            final String input = sb.toString();

            final List<Set<MatchResult<String>>> prefixResults = map.getAllPrefixes(input, ends,
                    MatchBudget.unlimited());
            assertThat(prefixResults).hasSize(ends.length);
            for (int t = 0; t < ends.length; t++) {
                final CharSequence prefix = input.subSequence(0, ends[t]);
                assertThat(prefixResults.get(t)).as("'%s'", prefix).isEqualTo(map.getAll(prefix));
            }
        }
    }

    @Test
    public void testThatPrefixMatchingStopsWhenNoStateIsActive() {
        final RegexMap<String> map = new RegexMap<>();
        map.put("(a)", "x");
        final String input = "a " + "b ".repeat(10_000) + "a";
        final MatchBudget budget = new MatchBudget(10, 100);
        final List<Set<MatchResult<String>>> results = map.getAllPrefixes(input, new int[] {1, 3, input.length()},
                budget);
        assertThat(results.get(0)).extracting(MatchResult::value).containsExactly("x");
        assertThat(results.get(1)).isEmpty();
        assertThat(results.get(2)).isEmpty();
        assertThat(budget.getUsedWork()).isLessThan(10);
    }
}
