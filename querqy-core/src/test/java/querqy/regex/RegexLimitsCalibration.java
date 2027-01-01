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

import querqy.rewriter.regexreplace.RegexReplacing;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Measures the matching work of realistic regex_replace rule sets, to calibrate the match-time defaults in
 * {@link RegexLimits}. Not a unit test: run {@link #main(String[])} manually.
 * <p>
 * For each rule set, the candidate loop of {@link RegexReplacing} (one pass per start token over up to
 * {@link RegexLimits#maxMatchSpanTokens()} tokens) is replayed against a {@link RegexMap}, so that the work and
 * the peak active-state count per query can be read from a {@link MatchBudget}.
 * </p>
 */
public class RegexLimitsCalibration {

    private static final RegexLimits UNLIMITED = RegexLimits.builder()
            .maxActiveStates(Integer.MAX_VALUE)
            .maxMatchWork(Long.MAX_VALUE)
            .maxStatesTotal(Long.MAX_VALUE)
            .build();

    private static final String[] WORDS = {
            "iphone", "galaxy", "pixel", "laptop", "notebook", "tablet", "monitor", "keyboard", "mouse", "headset",
            "speaker", "camera", "drone", "watch", "router", "printer", "scanner", "charger", "cable", "adapter",
            "shoe", "boot", "sneaker", "jacket", "shirt", "dress", "skirt", "trousers", "jeans", "sock",
            "red", "blue", "green", "black", "white", "pro", "max", "mini", "plus", "ultra"};

    public static void main(final String[] args) {
        if (args.length > 0 && args[0].equals("adversarial")) {
            adversarial();
            return;
        }
        final Random random = new Random(42);
        System.out.println("rules | head | queries | max query len | p50 work | p99 work | max work"
                + " | max peak active | p99 ms | max ms");
        for (final String head : new String[] {".*", "(.*) "})
        for (final int ruleCount : new int[] {100, 1_000, 5_000}) {
            // -Dshare=false measures without sharing leading loops and literal prefixes
            final RegexMap<String> map = new RegexMap<>(UNLIMITED,
                    Boolean.parseBoolean(System.getProperty("share", "true")));
            final List<String> rules = rules(ruleCount, head, random);
            for (final String rule : rules) {
                map.put(rule, rule);
            }
            final List<String> queries = queries(2_000, random);
            // warm up
            for (final String query : queries) {
                run(map, query);
            }
            final long[] work = new long[queries.size()];
            final double[] ms = new double[queries.size()];
            int maxPeak = 0;
            int maxLen = 0;
            for (int i = 0; i < queries.size(); i++) {
                final String query = queries.get(i);
                final long t0 = System.nanoTime();
                final MatchBudget budget = run(map, query);
                ms[i] = (System.nanoTime() - t0) / 1e6;
                work[i] = budget.getUsedWork();
                maxPeak = Math.max(maxPeak, budget.getPeakActiveStates());
                maxLen = Math.max(maxLen, query.length());
            }
            Arrays.sort(work);
            Arrays.sort(ms);
            System.out.printf("%d | %s | %d | %d | %d | %d | %d | %d | %.2f | %.2f%n", ruleCount, head.trim(),
                    queries.size(), maxLen,
                    work[work.length / 2], work[(int) (work.length * 0.99)], work[work.length - 1], maxPeak,
                    ms[(int) (ms.length * 0.99)], ms[ms.length - 1]);
        }

        System.out.println();
        System.out.println("Adversarial rule (a*)(a*)(a*), single token of n x 'a'");
        System.out.println("n | work | peak active | ms | ns per work unit");
        final RegexMap<String> adversarial = new RegexMap<>(UNLIMITED);
        adversarial.put("(a*)(a*)(a*)", "x");
        for (final int n : new int[] {25, 50, 75, 100, 150, 200}) {
            run(adversarial, "a".repeat(n)); // warm up
            final long t0 = System.nanoTime();
            final MatchBudget budget = run(adversarial, "a".repeat(n));
            final double millis = (System.nanoTime() - t0) / 1e6;
            System.out.printf("%d | %d | %d | %.1f | %.0f%n", n, budget.getUsedWork(), budget.getPeakActiveStates(),
                    millis, millis * 1e6 / budget.getUsedWork());
        }
    }

    /**
     * Wall time of adversarial queries through {@link RegexReplacing} under different limits.
     */
    static void adversarial() {
        final String[] queries = {
                "a".repeat(400),
                String.join(" ", java.util.Collections.nCopies(30, "a".repeat(95))),
                String.join(" ", java.util.Collections.nCopies(30, "a".repeat(60))),
                String.join(" ", java.util.Collections.nCopies(200, "a".repeat(40)))
        };
        final String[] names = {"1 x 400", "30 x 95", "30 x 60", "200 x 40"};
        System.out.println("max active | max work | query (tokens x len) | ms | result");
        for (final int maxActive : new int[] {5_000, 10_000}) {
            for (final long maxWork : new long[] {1_000_000L, 2_000_000L, 5_000_000L, 10_000_000L}) {
                final RegexLimits limits = RegexLimits.builder().maxActiveStates(maxActive).maxMatchWork(maxWork)
                        .build();
                final RegexReplacing replacing = new RegexReplacing(true, null, limits);
                replacing.put("(a*)(a*)(a*)", "x");
                for (int q = 0; q < queries.length; q++) {
                    replacing.replace(queries[q]); // warm up
                    final long t0 = System.nanoTime();
                    final boolean replaced = replacing.replace(queries[q]).isPresent();
                    System.out.printf("%d | %d | %s | %.1f | %s%n", maxActive, maxWork, names[q],
                            (System.nanoTime() - t0) / 1e6, replaced ? "replaced" : "limit hit");
                }
            }
        }
    }

    static MatchBudget run(final RegexMap<String> map, final String query) {
        final MatchBudget budget = new MatchBudget(UNLIMITED);
        final List<int[]> tokens = new ArrayList<>();
        int i = 0;
        while (i < query.length()) {
            while (i < query.length() && query.charAt(i) == ' ') i++;
            if (i >= query.length()) break;
            final int start = i;
            while (i < query.length() && query.charAt(i) != ' ') i++;
            tokens.add(new int[] {start, i});
        }
        final int span = RegexLimits.DEFAULTS.maxMatchSpanTokens();
        for (int s = 0; s < tokens.size(); s++) {
            final int startOffset = tokens.get(s)[0];
            final int endIdx = Math.min(tokens.size(), s + span);
            final int[] ends = new int[endIdx - s];
            for (int e = s; e < endIdx; e++) {
                ends[e - s] = tokens.get(e)[1] - startOffset;
            }
            map.getAllPrefixes(query.subSequence(startOffset, startOffset + ends[ends.length - 1]), ends, budget);
        }
        return budget;
    }

    /**
     * @param head The leading wildcard of the 10% of rules that have one, followed by a word
     */
    static List<String> rules(final int count, final String head, final Random random) {
        final List<String> rules = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            final String w1 = WORDS[random.nextInt(WORDS.length)] + (i / WORDS.length);
            final String w2 = WORDS[random.nextInt(WORDS.length)];
            rules.add(switch (i % 10) {
                // about 10% with a leading .*
                case 0 -> head + w2 + (i / WORDS.length);
                case 1, 2 -> w1 + " ?([0-9]{1,2}) ?(pro|max)?";
                case 3 -> "([0-9]+) ?(gb|tb|" + w2 + ")";
                case 4 -> w1 + " (" + w2 + "|" + WORDS[random.nextInt(WORDS.length)] + ")s?";
                case 5 -> "[a-z]+ " + w1;
                default -> w1 + " " + w2;
            });
        }
        return rules;
    }

    static List<String> queries(final int count, final Random random) {
        final List<String> queries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            final int tokens = 1 + random.nextInt(10);
            final StringBuilder sb = new StringBuilder();
            for (int t = 0; t < tokens; t++) {
                if (t > 0) sb.append(' ');
                if (random.nextInt(5) == 0) {
                    sb.append(random.nextInt(100));
                } else {
                    sb.append(WORDS[random.nextInt(WORDS.length)]);
                    if (random.nextBoolean()) sb.append(random.nextInt(Math.max(1, 5_000 / WORDS.length)));
                }
            }
            queries.add(sb.toString());
        }
        // a few long ones
        for (int i = 0; i < 20; i++) {
            final StringBuilder sb = new StringBuilder();
            for (int t = 0; t < 30; t++) {
                if (t > 0) sb.append(' ');
                sb.append(WORDS[random.nextInt(WORDS.length)]).append(random.nextInt(100));
            }
            queries.add(sb.toString());
        }
        return queries;
    }
}
