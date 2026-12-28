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
import querqy.model.EmptySearchEngineRequestAdapter;
import querqy.model.ExpandedQuery;
import querqy.model.Query;
import querqy.regex.RegexLimitExceededException;
import querqy.regex.RegexLimits;
import querqy.regex.RegexLimits.Limit;
import querqy.regex.RegexLimits.OnLimit;
import querqy.rewrite.RewriteLoggingConfig;
import querqy.rewrite.RewriterOutput;
import querqy.rewrite.logging.ActionLog;
import querqy.rewriter.regexreplace.RegexReplaceRewriterFactory;
import querqy.rewriter.regexreplace.RegexReplacing;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.MatcherAssert.assertThat;
import static querqy.QuerqyMatchers.bq;
import static querqy.QuerqyMatchers.dmq;
import static querqy.QuerqyMatchers.term;
import static querqy.model.convert.builder.BooleanQueryBuilder.bq;
import static querqy.model.convert.builder.ExpandedQueryBuilder.expanded;

public class RegexReplacingLimitsTest {

    private static final String LONG_A = "a".repeat(400);

    @Test(timeout = 2_000)
    public void testThatAmbiguousCapturesAreStoppedUnderSkip() {
        final RegexReplacing replacing = new RegexReplacing(true, null);
        replacing.put("(a*)(a*)(a*)", "x");

        final long t0 = System.nanoTime();
        final List<ActionLog> actionLogs = new ArrayList<>();
        final Optional<RegexReplacing.ReplacementResult> result = replacing.replace(LONG_A, actionLogs);
        final long millis = (System.nanoTime() - t0) / 1_000_000;

        assertThat(result).isEmpty();
        // Without limits this takes about 36 s. With the default limits it stops after about 160 ms (warm JIT);
        // the bound leaves room for a cold JIT and slow CI runners.
        assertThat(millis).isLessThan(1_000);
        assertThat(replacing.getLimitHitCount()).isEqualTo(1);
        assertThat(replacing.getLimitHitCount(Limit.MAX_ACTIVE_STATES)
                + replacing.getLimitHitCount(Limit.MAX_MATCH_WORK)).isEqualTo(1);
        assertThat(actionLogs).hasSize(1);
        assertThat(actionLogs.getFirst().getMessage()).startsWith("regex_replace limit exceeded: max_");
        assertThat(actionLogs.getFirst().getInstructions().getFirst().getType()).isEqualTo("limit_exceeded");

        replacing.replace(LONG_A);
        assertThat(replacing.getLimitHitCount()).isEqualTo(2);
    }

    @Test(timeout = 2_000)
    public void testThatAmbiguousCapturesThrowUnderFail() {
        final RegexReplacing replacing = new RegexReplacing(true, null,
                RegexLimits.builder().onLimit(OnLimit.FAIL).build());
        replacing.put("(a*)(a*)(a*)", "x");

        assertThatThrownBy(() -> replacing.replace(LONG_A))
                .isInstanceOf(RegexLimitExceededException.class)
                .isInstanceOf(IllegalArgumentException.class)
                .extracting(e -> ((RegexLimitExceededException) e).getLimit())
                .isEqualTo(Limit.MAX_ACTIVE_STATES);
        assertThat(replacing.getLimitHitCount(Limit.MAX_ACTIVE_STATES)).isEqualTo(1);
    }

    @Test(timeout = 2_000)
    public void testThatWorkBudgetStopsMatching() {
        final RegexReplacing replacing = new RegexReplacing(true, null,
                RegexLimits.builder().maxMatchWork(100).onLimit(OnLimit.FAIL).build());
        replacing.put("a", "x");

        assertThat(replacing.replace("a b a").map(RegexReplacing.ReplacementResult::replacement))
                .contains("x b x");
        assertThatThrownBy(() -> replacing.replace("a ".repeat(200)))
                .isInstanceOf(RegexLimitExceededException.class)
                .extracting(e -> ((RegexLimitExceededException) e).getLimit())
                .isEqualTo(Limit.MAX_MATCH_WORK);
    }

    @Test
    public void testThatLongCandidateIsSkippedButOtherRulesApplyUnderSkip() {
        final RegexReplacing replacing = new RegexReplacing(true, null,
                RegexLimits.builder().maxCandidateLength(10).build());
        replacing.put("a+", "x");
        replacing.put("cat", "dog");

        final List<ActionLog> actionLogs = new ArrayList<>();
        final Optional<RegexReplacing.ReplacementResult> result = replacing.replace("cat " + "a".repeat(11),
                actionLogs);

        assertThat(result.map(RegexReplacing.ReplacementResult::replacement)).contains("dog " + "a".repeat(11));
        assertThat(replacing.getLimitHitCount(Limit.MAX_CANDIDATE_LENGTH)).isEqualTo(1);
        assertThat(actionLogs).extracting(ActionLog::getMessage)
                .contains("regex_replace limit exceeded: max_candidate_length=10");
    }

    @Test
    public void testThatLongCandidateThrowsUnderFail() {
        final RegexReplacing replacing = new RegexReplacing(true, null,
                RegexLimits.builder().maxCandidateLength(10).onLimit(OnLimit.FAIL).build());
        replacing.put("cat", "dog");

        assertThat(replacing.replace("cat").map(RegexReplacing.ReplacementResult::replacement)).contains("dog");
        assertThatThrownBy(() -> replacing.replace("cat " + "a".repeat(11)))
                .isInstanceOf(RegexLimitExceededException.class)
                .extracting(e -> ((RegexLimitExceededException) e).getLimit())
                .isEqualTo(Limit.MAX_CANDIDATE_LENGTH);
    }

    @Test
    public void testThatHigherLimitsAllowWhatDefaultsStop() {
        final RegexReplacing defaults = new RegexReplacing(true, null);
        defaults.put("(a*)(a*)(a*)", "x");
        final String input = "a".repeat(120);
        assertThat(defaults.replace(input)).isEmpty();
        assertThat(defaults.getLimitHitCount()).isEqualTo(1);

        final RegexReplacing higher = new RegexReplacing(true, null, RegexLimits.builder()
                .maxActiveStates(1_000_000).maxMatchWork(100_000_000L).build());
        higher.put("(a*)(a*)(a*)", "x");
        assertThat(higher.replace(input).map(RegexReplacing.ReplacementResult::replacement)).contains("x");
        assertThat(higher.getLimitHitCount()).isZero();
    }

    @Test
    public void testThatLowerLimitsStopWhatDefaultsAllow() {
        final RegexReplacing defaults = new RegexReplacing(true, null);
        defaults.put("(a*)(a*)", "x");
        assertThat(defaults.replace("aaaaaaaa")).isPresent();

        final RegexReplacing lower = new RegexReplacing(true, null,
                RegexLimits.builder().maxActiveStates(5).build());
        lower.put("(a*)(a*)", "x");
        assertThat(lower.replace("aaaaaaaa")).isEmpty();
        assertThat(lower.getLimitHitCount(Limit.MAX_ACTIVE_STATES)).isEqualTo(1);
    }

    @Test
    public void testThatSpanAndDepthLimitsAreConfigurable() {
        final RegexReplacing replacing = new RegexReplacing(true, null,
                RegexLimits.builder().maxMatchSpanTokens(2).build());
        replacing.put("a b", "x");
        replacing.put("a b c", "y");
        assertThat(replacing.replace("a b c").map(RegexReplacing.ReplacementResult::replacement)).contains("x c");

        final RegexReplacing shallow = new RegexReplacing(true, null,
                RegexLimits.builder().maxReplacementDepth(1).build());
        shallow.put("a", "x");
        assertThat(shallow.replace("a a a").map(RegexReplacing.ReplacementResult::replacement)).isPresent();
    }

    @Test(timeout = 2_000)
    public void testThatRewriterLogsLimitHitAndLeavesQueryUnchanged() throws IOException {
        final RegexReplaceRewriterFactory factory = factory("(a*)(a*)(a*) => x", RegexLimits.DEFAULTS);
        final ExpandedQuery query = expanded(bq("b", LONG_A)).build();

        final RewriterOutput output = factory.createRewriter(null).rewrite(query, new DetailsLoggingAdapter());

        assertThat(output.getExpandedQuery()).isSameAs(query);
        assertThat(output.getRewriterLog()).isPresent();
        assertThat(output.getRewriterLog().get().hasAppliedRewriting()).isFalse();
        assertThat(output.getRewriterLog().get().getActionLogs()).extracting(ActionLog::getMessage)
                .containsExactly("regex_replace limit exceeded: max_active_states="
                        + RegexLimits.DEFAULT_MAX_ACTIVE_STATES);
        assertThat(factory.getLimitHitCount()).isEqualTo(1);
        assertThat(factory.getLimitHitCount(Limit.MAX_ACTIVE_STATES)).isEqualTo(1);
    }

    @Test
    public void testThatRewriterLogsReplacements() throws IOException {
        final RegexReplaceRewriterFactory factory = factory("cat => dog", RegexLimits.DEFAULTS);

        final RewriterOutput output = factory.createRewriter(null)
                .rewrite(expanded(bq("a", "cat")).build(), new DetailsLoggingAdapter());

        assertThat((Query) output.getExpandedQuery().getUserQuery(), bq(dmq(term("a")), dmq(term("dog"))));
        assertThat(output.getRewriterLog().get().getActionLogs()).extracting(ActionLog::getMessage)
                .containsExactly("a cat => dog");
    }

    @Test(timeout = 2_000)
    public void testThatRewriterThrowsUnderFail() throws IOException {
        final RegexReplaceRewriterFactory factory = factory("(a*)(a*)(a*) => x",
                RegexLimits.builder().onLimit(OnLimit.FAIL).build());
        final ExpandedQuery query = expanded(bq(LONG_A)).build();

        assertThatThrownBy(() -> factory.createRewriter(null).rewrite(query, new EmptySearchEngineRequestAdapter()))
                .isInstanceOf(RegexLimitExceededException.class);
    }

    @Test(timeout = 2_000)
    public void testThatRuleOverLimitFailsFactoryWithLine() {
        assertThatThrownBy(() -> factory("""
                ok => fine
                (a{1000}){1000} => x
                """, RegexLimits.DEFAULTS))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("max_states_per_pattern=10000")
                .hasMessageContaining("Found: (a{1000}){1000} => x")
                .hasCauseInstanceOf(RegexLimitExceededException.class);

        assertThatThrownBy(() -> factory("a{5000} => x", RegexLimits.DEFAULTS))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("max_repetition=1000")
                .hasMessageContaining("Found: a{5000} => x");
    }

    @Test
    public void testThatInvalidRuleFailsFactoryWithLine() {
        assertThatThrownBy(() -> factory("a{2,1} => x", RegexLimits.DEFAULTS))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("max < min")
                .hasMessageContaining("Found: a{2,1} => x");
    }

    @Test
    public void testThatFactoryLimitsCanBeRaised() throws IOException {
        assertThatThrownBy(() -> factory("a{5000} => x", RegexLimits.DEFAULTS)).isInstanceOf(IOException.class);
        factory("a{5000} => x", RegexLimits.builder().maxRepetition(5_000).maxStatesPerPattern(10_002).build());
    }

    private static RegexReplaceRewriterFactory factory(final String rules, final RegexLimits limits)
            throws IOException {
        return new RegexReplaceRewriterFactory("id1",
                new InputStreamReader(new ByteArrayInputStream(rules.getBytes(StandardCharsets.UTF_8))), true,
                limits);
    }

    private static class DetailsLoggingAdapter extends EmptySearchEngineRequestAdapter {
        @Override
        public RewriteLoggingConfig getRewriteLoggingConfig() {
            return RewriteLoggingConfig.details();
        }
    }
}
