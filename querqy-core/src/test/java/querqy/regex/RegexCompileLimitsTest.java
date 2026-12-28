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
import querqy.regex.RegexLimits.Limit;

import java.lang.management.ManagementFactory;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.Assume.assumeTrue;

public class RegexCompileLimitsTest {

    @Test(timeout = 2_000)
    public void testThatNestedRepetitionIsRejectedBeforeBuilding() {
        assertLimit(() -> new RegexMap<String>().put("(a{1000}){1000}", "x"), Limit.MAX_STATES_PER_PATTERN);
        assertLimit(() -> new RegexMap<String>().put("((a{100}){100}){100}", "x"), Limit.MAX_STATES_PER_PATTERN);
        assertLimit(() -> new RegexMap<String>().put("((((a{10}){10}){10}){10}){10}", "x"),
                Limit.MAX_STATES_PER_PATTERN);
    }

    @Test(timeout = 2_000)
    public void testThatLargeRepetitionCountIsRejected() {
        assertLimit(() -> new RegexMap<String>().put("a{100000}", "x"), Limit.MAX_REPETITION);
        assertLimit(() -> new RegexMap<String>().put("a{1,100000}", "x"), Limit.MAX_REPETITION);
        assertLimit(() -> new RegexMap<String>().put("a{100000,}", "x"), Limit.MAX_REPETITION);
    }

    @Test(timeout = 2_000)
    public void testThatIntOverflowInRepetitionCountIsRejected() {
        assertThatThrownBy(() -> new RegexMap<String>().put("a{99999999999}", "x"))
                .isInstanceOf(RegexLimitExceededException.class)
                .hasMessageContaining("at position 2")
                .hasMessageContaining("max_repetition=1000");
    }

    @Test
    public void testThatRepetitionUpToTheLimitIsAccepted() {
        final RegexMap<String> map = new RegexMap<>();
        map.put("a{1000}", "x");
        assertThat(map.getAll("a".repeat(1000))).hasSize(1);
        assertThat(map.getAll("a".repeat(999))).isEmpty();
    }

    @Test(timeout = 2_000)
    public void testThatDeepNestingIsRejectedWithoutStackOverflow() {
        final String pattern = "(".repeat(5_000) + "a" + ")".repeat(5_000);
        assertLimit(() -> new RegexMap<String>().put(pattern, "x"), Limit.MAX_NESTING_DEPTH);
    }

    @Test
    public void testThatNestingUpToTheLimitIsAccepted() {
        final RegexMap<String> map = new RegexMap<>();
        map.put("(".repeat(100) + "a" + ")".repeat(100), "x");
        assertThat(map.getAll("a")).hasSize(1);
    }

    @Test
    public void testThatRejectionDoesNotAllocateTheNfa() {
        assumeTrue(ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean);
        final com.sun.management.ThreadMXBean bean =
                (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        assumeTrue(bean.isThreadAllocatedMemorySupported() && bean.isThreadAllocatedMemoryEnabled());

        // warm up the parser and the estimate
        assertLimit(() -> new RegexMap<String>().put("(b{1000}){1000}", "x"), Limit.MAX_STATES_PER_PATTERN);

        final long threadId = Thread.currentThread().threadId();
        final long before = bean.getThreadAllocatedBytes(threadId);
        assertLimit(() -> new RegexMap<String>().put("(a{1000}){1000}", "x"), Limit.MAX_STATES_PER_PATTERN);
        final long allocated = bean.getThreadAllocatedBytes(threadId) - before;

        // building the NFA would take about 2,000,000 states x 500 bytes
        assertThat(allocated).isLessThan(1_000_000L);
    }

    @Test
    public void testThatEstimateEqualsReachableStates() {
        for (final String pattern : List.of(
                "a", "abc", "", "()", "(a)", "[a-z]", ".", "\\d", "(a|b)", "(a|bc|)", "(a|(b|c)d)e",
                "a?", "a*", "a+", "a{3}", "a{2,4}", "a{0,3}", "a{2,}", "a{0}", "a{0,0}b", "(ab){0}c",
                "(ab|c)*", "(a(b)?)+", "((a{2}){3}){2}", "(x(y|z){1,3})?w", "iphone ?([0-9]{1,2}) ?(pro|max)?",
                ".*schuhe", "([0-9]+) ?(gb|tb)", "(((a)))", "(a*)(a*)(a*)", "()*", "(a?)*b{0,2}")) {

            final RegexParser parser = new RegexParser();
            final List<Symbol> ast = parser.parse(pattern);
            final long estimate = NFACompiler.estimateStates(ast, Long.MAX_VALUE);
            final NFAFragment<String> fragment = new NFACompiler<String>().compileSequence(ast);

            assertThat(estimate).as(pattern).isEqualTo(NFADebugPrinter.countReachable(fragment.start));
        }
    }

    @Test
    public void testThatEstimateStopsAtCap() {
        final List<Symbol> ast = new RegexParser().parse("(a{1000}){1000}");
        assertThat(NFACompiler.estimateStates(ast, 10_000)).isGreaterThan(10_000);
        final RegexParser unlimited = new RegexParser(RegexLimits.builder().maxRepetition(Integer.MAX_VALUE).build());
        final List<Symbol> huge = unlimited.parse("((((a{2147483647}){2147483647}){2147483647}){2147483647})");
        assertThat(NFACompiler.estimateStates(huge, Long.MAX_VALUE)).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    public void testThatTotalStatesAreLimited() {
        final RegexMap<String> map = new RegexMap<>(RegexLimits.builder().maxStatesTotal(1_100).build());
        // a{100} = 200 states
        for (int i = 0; i < 5; i++) {
            map.put("a{100}" + i, "x" + i);
        }
        assertThat(map.getTotalStates()).isEqualTo(5 * 202);
        assertThatThrownBy(() -> map.put("b{100}", "y"))
                .isInstanceOf(RegexLimitExceededException.class)
                .hasMessageContaining("'b{100}'")
                .hasMessageContaining("max_states_total=1100")
                .extracting(e -> ((RegexLimitExceededException) e).getLimit()).isEqualTo(Limit.MAX_STATES_TOTAL);

        // the rejected pattern was not added
        assertThat(map.getTotalStates()).isEqualTo(5 * 202);
        assertThat(map.getAll("b".repeat(100))).isEmpty();
        assertThat(map.getAll("a".repeat(100) + "3")).extracting(MatchResult::value).containsExactly("x3");
    }

    @Test
    public void testThatDefaultTotalAcceptsManyRealisticRules() {
        final RegexMap<String> map = new RegexMap<>();
        for (int i = 0; i < 5_000; i++) {
            map.put("(word" + i + " ?([0-9]{1,2}) ?(pro|max)?)", "x" + i);
        }
        assertThat(map.getTotalStates()).isLessThan(RegexLimits.DEFAULTS.maxStatesTotal());
    }

    @Test
    public void testThatPrefixAndSuffixCountTowardsLimits() {
        final RegexMap<String> map = new RegexMap<>(RegexLimits.builder().maxStatesPerPattern(100).build());
        assertLimit(() -> map.put("a", "x", "b{51}", null), Limit.MAX_STATES_PER_PATTERN);
        assertLimit(() -> map.put("a", "x", null, "b{51}"), Limit.MAX_STATES_PER_PATTERN);
        assertThat(map.getTotalStates()).isZero();
    }

    @Test
    public void testThatLowerLimitsRejectWhatDefaultsAccept() {
        new RegexMap<String>().put("a{50}", "x");
        new RegexMap<String>().put("((a))", "x");

        assertLimit(() -> new RegexMap<String>(RegexLimits.builder().maxRepetition(10).build()).put("a{50}", "x"),
                Limit.MAX_REPETITION);
        assertLimit(() -> new RegexMap<String>(RegexLimits.builder().maxStatesPerPattern(50).build())
                .put("a{50}", "x"), Limit.MAX_STATES_PER_PATTERN);
        assertLimit(() -> new RegexMap<String>(RegexLimits.builder().maxNestingDepth(1).build()).put("((a))", "x"),
                Limit.MAX_NESTING_DEPTH);
    }

    @Test
    public void testThatHigherLimitsAcceptWhatDefaultsReject() {
        assertLimit(() -> new RegexMap<String>().put("a{2000}", "x"), Limit.MAX_REPETITION);

        final RegexMap<String> map = new RegexMap<>(RegexLimits.builder()
                .maxRepetition(2_000).maxStatesPerPattern(5_000).build());
        map.put("a{2000}", "x");
        assertThat(map.getAll("a".repeat(2000))).hasSize(1);
    }

    @Test
    public void testThatInvalidLimitsAreRejected() {
        assertThatThrownBy(() -> RegexLimits.builder().maxRepetition(0).build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxRepetition");
        assertThatThrownBy(() -> RegexLimits.builder().onLimit(null).build())
                .isInstanceOf(NullPointerException.class);
        assertThat(RegexLimits.DEFAULTS.toBuilder().build()).isEqualTo(RegexLimits.DEFAULTS);
    }

    @Test
    public void testThatSingleCompilePathMatchesLikeBefore() {
        // Repetitions are built from fresh copies now - check that captures still work across copies
        final RegexMap<String> map = new RegexMap<>();
        map.put("(ab){2,3}(c)?", "x");
        final Set<MatchResult<String>> results = map.getAll("ababab");
        assertThat(results).hasSize(1);
        final MatchResult<String> result = results.iterator().next();
        assertThat(result.groups().get(1).match().toString()).isEqualTo("ab");
        assertThat(result.groups().get(1).position()).isEqualTo(4);
        assertThat(result.groups()).doesNotContainKey(2);
        assertThat(map.getAll("ab")).isEmpty();
        assertThat(map.getAll(String.join("", Collections.nCopies(4, "ab")))).isEmpty();
    }

    private static void assertLimit(final Runnable runnable, final Limit limit) {
        assertThatThrownBy(runnable::run)
                .isInstanceOf(RegexLimitExceededException.class)
                .hasMessageContaining(limit.getSettingName())
                .extracting(e -> ((RegexLimitExceededException) e).getLimit()).isEqualTo(limit);
    }
}
