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

import static org.assertj.core.api.Assertions.assertThat;

public class CharacterClassTest {

    @Test
    public void testThatEquivalentClassesHaveTheSameKey() {
        assertSameKey("[a-zA-Z0-9]", "[0-9A-Za-z]", "[A-Z0-9a-z]", "[a-mn-zA-Z0-45-9]");
        assertSameKey("[abc]", "[a-c]", "[cba]", "[a-bc]", "[a-cb]");
        assertSameKey("[^a]", "[^aa]");
        assertSameKey("[a-z&&[^aeiou]]", "[b-df-hj-np-tv-z]");
        assertSameKey("[" + Character.MIN_VALUE + "-" + Character.MAX_VALUE + "]", "[^a&&[b]]");
    }

    @Test
    public void testThatDifferentClassesHaveDifferentKeys() {
        final List<String> classes = List.of("[a-z]", "[a-y]", "[b-z]", "[^a-z]", "[a-zA-Z]", "[a]", "[^a]", "[ab]",
                "[a-b&&[b]]");
        for (int i = 0; i < classes.size(); i++) {
            for (int j = i + 1; j < classes.size(); j++) {
                assertThat(key(classes.get(i))).as(classes.get(i) + " vs " + classes.get(j))
                        .isNotEqualTo(key(classes.get(j)));
            }
        }
    }

    @Test
    public void testThatTheKeyOfDotIsTheFullRange() {
        assertThat(new Symbol.AnyCharSymbol().getKey()).isEqualTo(key("[^a&&[b]]"));
    }

    @Test
    public void testThatCanonicalRangesMatchLikeTheClass() {
        final Random random = new Random(1180L);
        for (int i = 0; i < 300; i++) {
            final String text = randomClass(random, 0);
            final CharacterClass cc = CharClassParser.parse(text);
            final List<CharacterClass.Range> ranges = cc.canonicalRanges();

            for (int k = 1; k < ranges.size(); k++) {
                assertThat(ranges.get(k).from() - 1).as(text + " " + ranges).isGreaterThan(ranges.get(k - 1).to());
            }
            for (int c = Character.MIN_VALUE; c <= Character.MAX_VALUE; c++) {
                final char ch = (char) c;
                assertThat(ranges.stream().anyMatch(r -> r.contains(ch))).as(text + " on " + c)
                        .isEqualTo(cc.matches(ch));
            }
        }
    }

    private static String randomClass(final Random random, final int depth) {
        final StringBuilder sb = new StringBuilder("[");
        if (random.nextBoolean()) {
            sb.append('^');
        }
        final int items = 1 + random.nextInt(4);
        for (int i = 0; i < items; i++) {
            final char from = (char) ('a' + random.nextInt(8));
            if (random.nextBoolean()) {
                sb.append(from).append('-').append((char) (from + random.nextInt(5)));
            } else {
                sb.append(from);
            }
        }
        if (depth < 2 && random.nextInt(3) == 0) {
            sb.append("&&").append(randomClass(random, depth + 1));
        }
        return sb.append(']').toString();
    }

    private static void assertSameKey(final String... classes) {
        for (final String cls : classes) {
            assertThat(key(cls)).as(cls + " vs " + classes[0]).isEqualTo(key(classes[0]));
        }
    }

    private static String key(final String cls) {
        return CharClassParser.parse(cls).canonicalKey();
    }
}
