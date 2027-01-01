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
import querqy.regex.MatchResult.GroupMatch;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sharing states across patterns in a {@link RegexMap} - a leading loop over a character class like {@code .*},
 * {@code [a-z]+} or {@code (.*)}, and literal prefixes - must not change any match.
 */
public class RegexMapSharingTest {

    private static final String[] HEADS = {"", ".*", ".+", "(.*)", "(.+)", "(.*)?", ".{2,}", "(.*)(.*)", "(.*a)",
            "a", "ab", "ab ", "ba", "(.*) a", ".*ab", "(.*) ab",
            "[ab]+", "[ba]+", "[a-b]*", "([ab]+)", "\\d+", "(\\d*)", "[^a]*", "[a-c&&[^b]]+ ", "[ac]+ ab"};
    private static final String INPUT_ALPHABET = "abc1 ";

    @Test
    public void testThatSharingDoesNotChangeMatches() {
        final Random random = new Random(1180L);
        for (int i = 0; i < 1_000; i++) {
            final List<String> patterns = randomPatterns(random, 1 + random.nextInt(12));
            final RegexMap<Integer> shared = new RegexMap<>(RegexLimits.DEFAULTS, true);
            final RegexMap<Integer> unshared = new RegexMap<>(RegexLimits.DEFAULTS, false);
            for (int k = 0; k < patterns.size(); k++) {
                shared.put(patterns.get(k), k);
                unshared.put(patterns.get(k), k);
            }

            for (int j = 0; j < 20; j++) {
                final String input = randomString(random, 12);
                final int[] ends = new int[input.length()];
                for (int e = 0; e < ends.length; e++) {
                    ends[e] = e + 1;
                }
                final List<Set<MatchResult<Integer>>> expected = unshared.getAllPrefixes(input, ends,
                        MatchBudget.unlimited());
                final List<Set<MatchResult<Integer>>> actual = shared.getAllPrefixes(input, ends,
                        MatchBudget.unlimited());
                for (int e = 0; e < ends.length; e++) {
                    assertThat(byValue(actual.get(e)))
                            .as("patterns %s, input '%s'", patterns, input.substring(0, ends[e]))
                            .isEqualTo(byValue(expected.get(e)));
                }
            }
        }
    }

    @Test
    public void testThatSharedHeadsMatchLikeJavaRegex() {
        final Random random = new Random(11801L);
        for (int i = 0; i < 1_000; i++) {
            final List<String> patterns = randomPatterns(random, 2 + random.nextInt(8));
            final List<Pattern> javaPatterns = patterns.stream().map(Pattern::compile).toList();
            final RegexMap<Integer> map = new RegexMap<>();
            for (int k = 0; k < patterns.size(); k++) {
                map.put(patterns.get(k), k);
            }

            for (int j = 0; j < 20; j++) {
                final String input = randomString(random, 10);
                final Map<Integer, MatchResult<Integer>> actual = new HashMap<>();
                for (final MatchResult<Integer> result : map.getAll(input)) {
                    assertThat(actual.put(result.value(), result)).as("one result per pattern").isNull();
                }
                for (int k = 0; k < patterns.size(); k++) {
                    final Matcher matcher = javaPatterns.get(k).matcher(input);
                    final String description = "pattern '" + patterns.get(k) + "', input '" + input + "' among "
                            + patterns;
                    if (matcher.matches()) {
                        assertThat(actual).as(description).containsKey(k);
                        RegexDifferentialTest.assertGroups(actual.get(k), matcher, patterns.get(k), input);
                    } else {
                        assertThat(actual).as(description).doesNotContainKey(k);
                    }
                }
            }
        }
    }

    @Test
    public void testThatTheLeadingLoopIsGreedy() {
        final RegexMap<String> map = new RegexMap<>();
        map.put("(.*)(\\d+)", "digits");
        map.put("(.*)b(.*)", "b");
        map.put("(.*)a?", "optional");
        map.put("(.+)", "all");

        final Map<String, Map<Integer, GroupMatch>> results = groupsByValue(map.getAll("ab12b3"));
        assertThat(results.get("digits").get(1).match().toString()).isEqualTo("ab12b");
        assertThat(results.get("digits").get(2).match().toString()).isEqualTo("3");
        assertThat(results.get("b").get(1).match().toString()).isEqualTo("ab12");
        assertThat(results.get("b").get(2).match().toString()).isEqualTo("3");
        assertThat(results.get("optional").get(1).match().toString()).isEqualTo("ab12b3");
        assertThat(results.get("all").get(1).match().toString()).isEqualTo("ab12b3");
    }

    @Test
    public void testThatRemaindersThatMatchEmptyStillMatch() {
        final RegexMap<String> map = new RegexMap<>();
        map.put(".*a?", "optional");
        map.put(".*", "any");
        map.put(".+b*", "plus");

        assertThat(values(map.getAll("bbb"))).containsExactlyInAnyOrder("optional", "any", "plus");
        assertThat(values(map.getAll("x"))).containsExactlyInAnyOrder("optional", "any", "plus");
    }

    @Test
    public void testThatLeadingCharacterClassLoopsAreShared() {
        final RegexMap<Integer> shared = new RegexMap<>();
        final RegexMap<Integer> unshared = new RegexMap<>(RegexLimits.DEFAULTS, false);
        for (int i = 0; i < 1_000; i++) {
            for (final RegexMap<Integer> map : List.of(shared, unshared)) {
                map.put("[a-z]+ " + word(i), i);
                // written differently, same characters: shares the loop
                map.put((i % 2 == 0 ? "[a-zA-Z0-9]+ " : "[0-9A-Za-z]+ ") + word(i + 1_000), 1_000 + i);
                map.put("(\\d+) ?" + word(i + 2_000), 2_000 + i);
            }
        }
        final String input = "Some words 42 and an item " + word(7) + " X1 " + word(1_003) + " 7" + word(2_005);

        final MatchBudget sharedBudget = new MatchBudget(RegexLimits.DEFAULTS);
        final MatchBudget unsharedBudget = new MatchBudget(RegexLimits.builder().maxActiveStates(Integer.MAX_VALUE)
                .maxMatchWork(Long.MAX_VALUE).build());
        assertThat(values(shared.getAll("item " + word(7), sharedBudget))).containsExactly(7);
        assertThat(values(shared.getAll("X1 " + word(1_003)))).containsExactly(1_003);
        assertThat(values(shared.getAll("7" + word(2_005)))).containsExactly(2_005);
        assertThat(groupsByValue(shared.getAll("77 " + word(2_005))).get(2_005).get(1).match().toString())
                .isEqualTo("77");

        final MatchBudget sharedLong = new MatchBudget(RegexLimits.DEFAULTS);
        shared.getAll(input, sharedLong);
        unshared.getAll(input, unsharedBudget);
        assertThat(unsharedBudget.getPeakActiveStates()).isGreaterThan(2_000);
        assertThat(sharedLong.getPeakActiveStates()).isLessThan(50);
        assertThat(sharedLong.getUsedWork()).isLessThan(unsharedBudget.getUsedWork() / 20);
    }

    @Test
    public void testThatLiteralPrefixesAreShared() {
        final RegexMap<Integer> shared = new RegexMap<>();
        final RegexMap<Integer> unshared = new RegexMap<>(RegexLimits.DEFAULTS, false);
        for (int i = 0; i < 1_000; i++) {
            shared.put("(.*) pixel" + i, i);
            unshared.put("(.*) pixel" + i, i);
            shared.put("pixel" + i + " ?(pro|max)?", -i);
            unshared.put("pixel" + i + " ?(pro|max)?", -i);
        }
        final String input = "new pixel 7 pixel42";

        final MatchBudget sharedBudget = new MatchBudget(RegexLimits.DEFAULTS);
        final MatchBudget unsharedBudget = new MatchBudget(RegexLimits.builder().maxMatchWork(Long.MAX_VALUE)
                .build());
        assertThat(values(shared.getAll(input, sharedBudget))).containsExactly(42);
        assertThat(values(unshared.getAll(input, unsharedBudget))).containsExactly(42);

        assertThat(unsharedBudget.getPeakActiveStates()).isGreaterThan(1_000);
        assertThat(sharedBudget.getPeakActiveStates()).isLessThan(50);
    }

    @Test
    public void testThatPatternsEndingInsideASharedPrefixMatch() {
        final RegexMap<String> map = new RegexMap<>();
        map.put("ab", "ab");
        map.put("abc", "abc");
        map.put("ab+c", "ab+c");
        map.put("abcd?", "abcd?");
        map.put("a(b)c", "a(b)c");

        assertThat(values(map.getAll("ab"))).containsExactlyInAnyOrder("ab");
        assertThat(values(map.getAll("abc"))).containsExactlyInAnyOrder("abc", "ab+c", "abcd?", "a(b)c");
        assertThat(values(map.getAll("abbc"))).containsExactlyInAnyOrder("ab+c");
        assertThat(values(map.getAll("abcd"))).containsExactlyInAnyOrder("abcd?");
        assertThat(groupsByValue(map.getAll("abc")).get("a(b)c").get(1).position()).isEqualTo(1);
    }

    @Test
    public void testThatTheSharedLoopIsCountedOnce() {
        final RegexMap<String> shared = new RegexMap<>();
        final RegexMap<String> unshared = new RegexMap<>(RegexLimits.DEFAULTS, false);
        for (final RegexMap<String> map : List.of(shared, unshared)) {
            map.put(".*a", "a");
            map.put(".*b", "b");
            map.put("(.*)c", "c");
        }
        // .* = 3 states, + 1 exit state; a = 2 states; (.*) = 3 + 1
        assertThat(shared.getTotalStates()).isEqualTo(4 + 2 + 2 + 4 + 2);
        assertThat(unshared.getTotalStates()).isEqualTo(3 * 5);
    }

    @Test
    public void testThatARejectedPatternDoesNotCreateASharedLoop() {
        final RegexMap<String> map = new RegexMap<>(RegexLimits.builder().maxStatesTotal(10).build());
        try {
            map.put(".*" + "a".repeat(10), "x");
        } catch (final RegexLimitExceededException e) {
            assertThat(e.getLimit()).isEqualTo(RegexLimits.Limit.MAX_STATES_TOTAL);
        }
        assertThat(map.getTotalStates()).isZero();
        map.put(".*a", "a"); // 4 + 2: still counts the loop
        assertThat(map.getTotalStates()).isEqualTo(6);
        assertThat(values(map.getAll("ba"))).containsExactly("a");
    }

    @Test
    public void testThatActiveStatesDoNotGrowWithTheNumberOfLeadingLoops() {
        final RegexMap<Integer> shared = new RegexMap<>();
        final RegexMap<Integer> unshared = new RegexMap<>(RegexLimits.DEFAULTS, false);
        for (int i = 0; i < 1_000; i++) {
            shared.put(".*" + word(i), i);
            unshared.put(".*" + word(i), i);
            shared.put("(.*)" + word(i + 1_000), -i);
            unshared.put("(.*)" + word(i + 1_000), -i);
        }
        final String input = "some words and an item " + word(7);

        final MatchBudget sharedBudget = new MatchBudget(RegexLimits.DEFAULTS);
        final MatchBudget unsharedBudget = new MatchBudget(RegexLimits.builder().maxMatchWork(Long.MAX_VALUE)
                .build());
        assertThat(values(shared.getAll(input, sharedBudget))).containsExactlyInAnyOrder(7);
        assertThat(values(unshared.getAll(input, unsharedBudget))).containsExactlyInAnyOrder(7);

        assertThat(unsharedBudget.getPeakActiveStates()).isGreaterThan(2_000);
        // The exit state of the shared loop indexes the remainders by their first character, so only the rules whose
        // remainder starts with the current character get a thread. (Rules whose remainders all start with the
        // same character, like "(.*) word", still get a thread each at every occurrence of that character.)
        assertThat(sharedBudget.getPeakActiveStates()).isLessThan(200);
        assertThat(sharedBudget.getUsedWork()).isLessThan(unsharedBudget.getUsedWork() / 20);
    }

    /**
     * @return A distinct word of three letters, so that the words' first letters are spread like in real rules
     */
    private static String word(final int i) {
        return "" + (char) ('a' + i % 26) + (char) ('a' + (i / 26) % 26) + (char) ('a' + (i / 676) % 26);
    }

    private static List<String> randomPatterns(final Random random, final int count) {
        // Heads with literals make patterns share literal prefixes, often several characters long
        final List<String> patterns = new ArrayList<>(count);
        for (int k = 0; k < count; k++) {
            final String head = HEADS[random.nextInt(HEADS.length)];
            // a remainder without top-level alternation, so that the head applies to the whole pattern
            final String remainder = random.nextInt(6) == 0 ? ""
                    : new RegexDifferentialTest.PatternGenerator(random).sequence();
            patterns.add(head.isEmpty() && remainder.isEmpty() ? "a" : head + remainder);
        }
        return patterns;
    }

    private static String randomString(final Random random, final int maxLength) {
        final int length = 1 + random.nextInt(maxLength);
        final StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(INPUT_ALPHABET.charAt(random.nextInt(INPUT_ALPHABET.length())));
        }
        return sb.toString();
    }

    private static <V> Map<V, Map<Integer, GroupMatch>> groupsByValue(final Set<MatchResult<V>> results) {
        final Map<V, Map<Integer, GroupMatch>> map = new HashMap<>();
        for (final MatchResult<V> result : results) {
            assertThat(map.put(result.value(), result.groups())).isNull();
        }
        return map;
    }

    /**
     * Values with their groups as text@position, comparable across maps
     */
    private static <V> Map<V, Map<Integer, String>> byValue(final Set<MatchResult<V>> results) {
        final Map<V, Map<Integer, String>> map = new HashMap<>();
        groupsByValue(results).forEach((value, groups) -> {
            final Map<Integer, String> texts = new HashMap<>();
            groups.forEach((g, m) -> texts.put(g, m.match() + "@" + m.position()));
            map.put(value, texts);
        });
        return map;
    }

    private static <V> List<V> values(final Set<MatchResult<V>> results) {
        return results.stream().map(MatchResult::value).toList();
    }
}
