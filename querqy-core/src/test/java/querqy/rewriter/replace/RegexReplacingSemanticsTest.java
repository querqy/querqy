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
package querqy.rewriter.replace;

import org.junit.Test;
import querqy.regex.RegexLimits;
import querqy.rewriter.regexreplace.RegexReplaceRewriterFactory;
import querqy.rewriter.regexreplace.RegexReplacing;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Rule syntax and replacement semantics of {@link RegexReplacing}.
 */
public class RegexReplacingSemanticsTest {

    @Test
    public void testThatErrorPositionsReferToTheRuleAsWritten() {
        assertRuleError("a{5000} => x", "at position 2");
        assertRuleError("(a => x", "Unclosed '(' at position 2");
        assertRuleError("a) => x", "Unmatched ')' at position 1");
        assertRuleError("a{2,1} => x", "max < min in quantifier at position 6");
        assertRuleError("ab\\q => x", "Illegal escape: \\q at position 4");
    }

    @Test
    public void testThatFullNestingDepthIsAvailable() throws IOException {
        final int depth = RegexLimits.DEFAULT_MAX_NESTING_DEPTH;
        factory("(".repeat(depth) + "a" + ")".repeat(depth) + " => x");
        assertRuleError("(".repeat(depth + 1) + "a" + ")".repeat(depth + 1) + " => x", "max_nesting_depth=100");
    }

    @Test
    public void testTopLevelAlternation() {
        final RegexReplacing replacing = new RegexReplacing(true, null);
        replacing.put("iphone|ipad", "apple");
        replacing.put("x (1|2)|y", "z${1}");

        assertReplacement(replacing, "new iphone case", "new apple case");
        assertReplacement(replacing, "ipad", "apple");
        assertReplacement(replacing, "a x 2 b", "a z2 b");
        assertReplacement(replacing, "y", "z");
        assertThat(replacing.replace("iphoneipad")).isEmpty();
    }

    @Test
    public void testThatGroupZeroIsTheWholeMatch() {
        final RegexReplacing replacing = new RegexReplacing(true, null);
        replacing.put("(\\d+) ?(gb|tb)", "[${0}] ${1}${2}");

        assertReplacement(replacing, "ssd 512 gb fast", "ssd [512 gb] 512gb fast");
    }

    @Test
    public void testThatUnmatchedGroupsAreEmpty() {
        final RegexReplacing replacing = new RegexReplacing(true, null);
        replacing.put("(a)?b(c)?", "${1}-${2}");

        assertReplacement(replacing, "b", "-");
        assertReplacement(replacing, "abc", "a-c");
    }

    @Test
    public void testThatCapturesAreGreedyLeftmostFirst() {
        final RegexReplacing replacing = new RegexReplacing(true, null);
        replacing.put("(a*)(a+)", "${1}-${2}");
        replacing.put("x(y|yz)(z?)", "${1}-${2}");
        replacing.put("(\\d+)(\\d)(gb)?", "${1}/${2}/${3}");

        assertReplacement(replacing, "aaa", "aa-a");
        assertReplacement(replacing, "xyz", "y-z");
        assertReplacement(replacing, "1234gb", "123/4/gb");
        assertReplacement(replacing, "1234", "123/4/");
    }

    @Test
    public void testThatTheLaterRuleWinsWhenRulesMatchTheSameSpan() {
        final RegexReplacing replacing = new RegexReplacing(true, null);
        replacing.put("(a+)b", "first ${1}");
        replacing.put("a(a*)b", "second ${1}");

        assertReplacement(replacing, "x aab y", "x second a y");

        final RegexReplacing reversed = new RegexReplacing(true, null);
        reversed.put("a(a*)b", "second ${1}");
        reversed.put("(a+)b", "first ${1}");

        assertReplacement(reversed, "x aab y", "x first aa y");
    }

    @Test
    public void testThatRulesSharingAStartKeepTheirOwnCaptures() {
        final RegexReplacing replacing = new RegexReplacing(true, null);
        replacing.put("(a)b", "1:${1}");
        replacing.put("ac(d)?", "2:${1}");
        replacing.put("(a)(e)", "3:${1}${2}");

        assertReplacement(replacing, "ab", "1:a");
        assertReplacement(replacing, "ac", "2:");
        assertReplacement(replacing, "acd", "2:d");
        assertReplacement(replacing, "ae", "3:ae");
    }

    private static void assertReplacement(final RegexReplacing replacing, final String input, final String expected) {
        assertThat(replacing.replace(input).map(RegexReplacing.ReplacementResult::replacement)).contains(expected);
    }

    private static void assertRuleError(final String rules, final String messagePart) {
        assertThatThrownBy(() -> factory(rules))
                .isInstanceOf(IOException.class)
                .hasMessageContaining(messagePart)
                .hasMessageContaining("Found: " + rules);
    }

    private static RegexReplaceRewriterFactory factory(final String rules) throws IOException {
        return new RegexReplaceRewriterFactory("id",
                new InputStreamReader(new ByteArrayInputStream(rules.getBytes(StandardCharsets.UTF_8))), true);
    }
}
