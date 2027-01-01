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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks that {@link RegexMap} matches like {@link java.util.regex}: the same inputs match, and every capture
 * group has the same text and position (leftmost-first, greedy semantics).
 * <p>
 * Patterns are generated randomly from the syntax that both engines support. Excluded are loops ({@code *},
 * {@code +}, {@code {n,}}, {@code {n,m}}) over a body that can match the empty string, where java.util.regex has
 * special rules for empty iterations, and the empty input, which {@link RegexMap} doesn't match (see
 * {@link RegexMap#put(String, Object)}).
 * </p>
 * <p>
 * Captures of groups nested inside a quantified group are not compared, as java.util.regex gets some of them
 * wrong:
 * </p>
 * <ul>
 *     <li>It sometimes reports such a group from an earlier iteration of the outer group. For example, it matches
 *     {@code ((b)+y)+} against {@code bbybby} with group 2 at position 1, where other engines (and
 *     {@link RegexMap}) report the last iteration, position 4.</li>
 *     <li>It keeps such a group from an alternative that it backtracked out of. For example, it matches
 *     {@code ((a)){1}b|.a} against {@code aa} with group 2 = {@code a}, although the first alternative didn't
 *     match.</li>
 * </ul>
 * <p>
 * {@link #testThatNestedGroupsInRepetitionsCaptureTheLastIteration()} covers these cases.
 * </p>
 */
public class RegexDifferentialTest {

    private static final String INPUT_ALPHABET = "abc1 ";

    @Test
    public void testThatSinglePatternsMatchLikeJavaRegex() {
        final Random random = new Random(20270101L);
        for (int i = 0; i < 4_000; i++) {
            final String pattern = new PatternGenerator(random).pattern();
            final RegexMap<String> map = new RegexMap<>();
            map.put(pattern, pattern);
            final Pattern javaPattern = Pattern.compile(pattern);

            for (int j = 0; j < 10; j++) {
                final String input = input(random, javaPattern, pattern);
                final Set<MatchResult<String>> actual = map.getAll(input);
                final Matcher matcher = javaPattern.matcher(input);
                if (matcher.matches()) {
                    assertThat(actual).as(describe(pattern, input)).hasSize(1);
                    assertGroups(actual.iterator().next(), matcher, pattern, input);
                } else {
                    assertThat(actual).as(describe(pattern, input)).isEmpty();
                }
            }
        }
    }

    @Test
    public void testThatManyPatternsInOneMapMatchLikeJavaRegex() {
        final Random random = new Random(1178L);
        for (int i = 0; i < 500; i++) {
            final RegexMap<Integer> map = new RegexMap<>();
            final List<String> patterns = new ArrayList<>();
            final List<Pattern> javaPatterns = new ArrayList<>();
            final int count = 2 + random.nextInt(10);
            for (int k = 0; k < count; k++) {
                final String pattern = new PatternGenerator(random).pattern();
                patterns.add(pattern);
                javaPatterns.add(Pattern.compile(pattern));
                map.put(pattern, k);
            }

            for (int j = 0; j < 20; j++) {
                final int k0 = random.nextInt(count);
                final String input = input(random, javaPatterns.get(k0), patterns.get(k0));
                final Map<Integer, MatchResult<Integer>> actual = new HashMap<>();
                for (final MatchResult<Integer> result : map.getAll(input)) {
                    assertThat(actual.put(result.value(), result)).as("one result per pattern").isNull();
                }

                for (int k = 0; k < count; k++) {
                    final Matcher matcher = javaPatterns.get(k).matcher(input);
                    final String description = describe(patterns.get(k), input) + " among " + patterns;
                    if (matcher.matches()) {
                        assertThat(actual).as(description).containsKey(k);
                        assertGroups(actual.get(k), matcher, patterns.get(k), input);
                    } else {
                        assertThat(actual).as(description).doesNotContainKey(k);
                    }
                }
            }
        }
    }

    @Test
    public void testThatNestedGroupsInRepetitionsCaptureTheLastIteration() {
        assertCaptures("((b)+y)+", "bbybby", "bby@3", "b@4");
        assertCaptures("((b){1,}\\d?[^a])+", "bb1 bb", "bb@4", "b@4");
        assertCaptures("((a)|b)+", "ab", "b@1", "a@0");
        assertCaptures("(a(b)?)+", "aba", "a@2", "b@1");
        assertCaptures("((a|b)(c)?)*", "acb", "b@2", "b@2", "c@1");
        assertCaptures("((a)){1}b|.a", "aa", null, null);
        assertCaptures("((a))?b|.a", "aa", null, null);
    }

    /**
     * @param expected "text@position" per group, or null for a group without a match
     */
    private static void assertCaptures(final String pattern, final String input, final String... expected) {
        final RegexMap<String> map = new RegexMap<>();
        map.put(pattern, pattern);
        final Set<MatchResult<String>> results = map.getAll(input);
        assertThat(results).as(describe(pattern, input)).hasSize(1);
        final Map<Integer, GroupMatch> groups = results.iterator().next().groups();
        for (int g = 1; g <= expected.length; g++) {
            final GroupMatch group = groups.get(g);
            assertThat(group == null ? null : group.match() + "@" + group.position())
                    .as(describe(pattern, input) + ", group " + g)
                    .isEqualTo(expected[g - 1]);
        }
    }

    static void assertGroups(final MatchResult<?> result, final Matcher matcher, final String pattern,
                                     final String input) {
        final Map<Integer, GroupMatch> groups = result.groups();
        assertThat(groups.get(0).match().toString()).isEqualTo(input);
        final Set<Integer> notCompared = groupsInsideQuantifiedGroups(pattern);
        for (int g = 1; g <= matcher.groupCount(); g++) {
            if (notCompared.contains(g)) {
                continue;
            }
            final String description = describe(pattern, input) + ", group " + g;
            if (matcher.group(g) == null) {
                assertThat(groups).as(description).doesNotContainKey(g);
            } else {
                assertThat(groups).as(description).containsKey(g);
                assertThat(groups.get(g).match().toString()).as(description).isEqualTo(matcher.group(g));
                assertThat(groups.get(g).position()).as(description).isEqualTo(matcher.start(g));
            }
        }
    }

    /**
     * Mostly inputs that match (found by random search), so that captures get compared, plus some random ones.
     */
    private static String input(final Random random, final Pattern pattern, final String patternString) {
        final boolean wantMatch = random.nextInt(4) != 0;
        String candidate = randomString(random);
        if (wantMatch) {
            for (int attempt = 0; attempt < 200 && !pattern.matcher(candidate).matches(); attempt++) {
                candidate = randomString(random);
            }
        }
        return candidate;
    }

    private static String randomString(final Random random) {
        final int length = 1 + random.nextInt(8);
        final StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(INPUT_ALPHABET.charAt(random.nextInt(INPUT_ALPHABET.length())));
        }
        return sb.toString();
    }

    /**
     * @return The numbers of the groups that are nested inside a group with a quantifier
     */
    static Set<Integer> groupsInsideQuantifiedGroups(final String pattern) {
        final Deque<int[]> open = new ArrayDeque<>(); // {group, start}
        final List<int[]> quantified = new ArrayList<>(); // {start, end}
        final List<int[]> groups = new ArrayList<>(); // {group, start, end}
        int groupCount = 0;
        for (int i = 0; i < pattern.length(); i++) {
            final char c = pattern.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '[') {
                i = pattern.indexOf(']', i);
            } else if (c == '(') {
                open.push(new int[] {++groupCount, i});
            } else if (c == ')') {
                final int[] group = open.pop();
                groups.add(new int[] {group[0], group[1], i});
                if (i + 1 < pattern.length() && "?*+{".indexOf(pattern.charAt(i + 1)) >= 0) {
                    quantified.add(new int[] {group[1], i});
                }
            }
        }
        final Set<Integer> result = new HashSet<>();
        for (final int[] group : groups) {
            for (final int[] outer : quantified) {
                if (outer[0] < group[1] && group[2] < outer[1]) {
                    result.add(group[0]);
                }
            }
        }
        return result;
    }

    private static String describe(final String pattern, final String input) {
        return "pattern '" + pattern + "', input '" + input + "'";
    }

    /**
     * Generates patterns over the syntax that both {@link RegexParser} and java.util.regex support.
     */
    static final class PatternGenerator {

        private static final String[] ATOMS = {"a", "b", "c", "1", " ", ".", "\\d", "[ab]", "[^a]", "[a-c]"};

        private final Random random;

        PatternGenerator(final Random random) {
            this.random = random;
        }

        String pattern() {
            return alternation(0).text;
        }

        /**
         * @return A pattern without top-level alternation
         */
        String sequence() {
            return sequence(0).text;
        }

        private record Part(String text, boolean nullable) {}

        private Part alternation(final int depth) {
            final int branches = random.nextInt(5) == 0 ? 2 + random.nextInt(2) : 1;
            final StringBuilder sb = new StringBuilder();
            boolean nullable = false;
            for (int i = 0; i < branches; i++) {
                if (i > 0) sb.append('|');
                final Part sequence = sequence(depth);
                sb.append(sequence.text);
                nullable |= sequence.nullable;
            }
            return new Part(sb.toString(), nullable);
        }

        private Part sequence(final int depth) {
            final int length = 1 + random.nextInt(3);
            final StringBuilder sb = new StringBuilder();
            boolean nullable = true;
            for (int i = 0; i < length; i++) {
                final Part atom = quantified(depth);
                sb.append(atom.text);
                nullable &= atom.nullable;
            }
            return new Part(sb.toString(), nullable);
        }

        private Part quantified(final int depth) {
            final Part atom;
            if (depth < 3 && random.nextInt(4) == 0) {
                final Part inner = alternation(depth + 1);
                atom = new Part("(" + inner.text + ")", inner.nullable);
            } else {
                atom = new Part(ATOMS[random.nextInt(ATOMS.length)], false);
            }

            final int choice = random.nextInt(10);
            if (choice < 5) {
                return atom;
            }
            if (choice == 5) {
                return new Part(atom.text + "?", true);
            }
            if (atom.nullable) {
                // loops over a body that can match empty: java.util.regex has special rules for empty iterations
                return atom;
            }
            return switch (choice) {
                case 6 -> new Part(atom.text + "*", true);
                case 7 -> new Part(atom.text + "+", false);
                case 8 -> {
                    final int n = random.nextInt(3);
                    yield new Part(atom.text + "{" + n + "}", n == 0);
                }
                default -> {
                    final int n = random.nextInt(3);
                    final int m = n + random.nextInt(3);
                    yield random.nextBoolean()
                            ? new Part(atom.text + "{" + n + "," + m + "}", n == 0)
                            : new Part(atom.text + "{" + n + ",}", n == 0);
                }
            };
        }
    }
}
