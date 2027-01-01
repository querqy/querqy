# ADR-0008: Resource limits for the regex engine behind `regex_replace`

- **Status:** Accepted
- **Date:** 2026-12-28
- **Area:** Querqy core — `querqy.regex`, `querqy.rewriter.regexreplace`
- **Relates to:** querqy/querqy#1174, branch `issue1174-regex-limits`

## Context

The `regex_replace` rewriter compiles all its rules into one NFA (`RegexMap`) and matches every
query against it (`NFAMatcher`, driven by `RegexReplacing`). Nothing bounded the resources this
takes:

- **Compiling.** `{n}`/`{n,m}` accepted any count, and `RegexParser.parseNumber` overflowed
  silently. `NFACompiler.applyQuantifier` expanded repetitions eagerly, so nested repetitions
  multiply. The 16-byte pattern `(a{1000}){1000}` builds about 2,000,000 states, at roughly
  500 bytes each, and runs out of memory with `-Xmx256m`. In addition, the compiler built each
  quantified fragment once and then cloned it for every copy, so the original was garbage. With
  nested `?`, for example, the allocation was quadratic in the nesting depth, while the
  resulting NFA was linear. The parser, the compiler and `cloneState` recursed, so deeply nested
  groups overflowed the stack.
- **Matching.** An active state includes its capture history in `equals`/`hashCode`, so the
  same NFA state is kept once per distinct capture history. For `g` ambiguous groups, the
  active-state set grows like O(n^(g-1)) with the input length: `(a*)(a*)(a*)` takes about 36 s
  on a single 400-character token. The engine doesn't backtrack, so this is polynomial, not
  exponential.
- **Candidate loop.** `RegexReplacing.findAllMatches` ran the NFA from scratch for every
  token-aligned candidate, that is, up to 32 times per start token, each time re-processing the
  shared prefix. Calibration showed that this made legitimate rule sets expensive (for 1,000
  rules, up to 14.6M work units for a 30-token query). That left no room for a work budget that
  both stops adversarial input quickly and never affects legitimate queries.

The limits must protect the search engine from whoever writes the rules, so rewriter
configurations must not be able to raise them. Search engine integrations do need to tune them.

## Decision

- **One value type.** `querqy.regex.RegexLimits` (a record with `DEFAULTS`, `builder()` and
  `toBuilder()`) holds all limits. Querqy defines the defaults; integrations pass their own
  instance (for example built from node settings) to new constructor overloads of `RegexMap`,
  `RegexReplacing`, `RegexReplaceRewriterRulesParser` and `RegexReplaceRewriterFactory`. The
  existing constructors use `RegexLimits.DEFAULTS`. Nothing reads the limits from the rewriter
  configuration.
- **Compile-time limits**, checked before anything is allocated:
  - `maxRepetition` (1,000, as in RE2): the parser rejects larger counts, including overflowing ones.
  - `maxNestingDepth` (100): the parser rejects deeper groups. This bounds the recursion depth of
    the parser, the compiler and the size estimate.
  - `maxStatesPerPattern` (10,000, about 5 MB): `NFACompiler.estimateStates` computes the exact
    NFA size from the parsed pattern with saturating arithmetic. Tests check that it equals the
    number of states reachable in the compiled NFA.
  - `maxStatesTotal` (250,000, about 140 MB): `RegexMap` keeps a running total over all
    patterns (and, until ADR-0009 removed them, prefixes and suffixes).

  Violations throw `RegexLimitExceededException`. `RegexReplaceRewriterRulesParser` turns it,
  like any other invalid pattern, into an `IOException` that contains the rule line.
- **The compiler builds each copy fresh.** Each copy of a repetition is now built anew from the
  parsed pattern, instead of being cloned from a discarded original, and `x{0}` builds nothing.
  The allocated states are then exactly the states that the estimate counts, and the recursive
  `cloneFragment`/`cloneState` are gone.
- **Single pass per start token.** All candidates from one start token share their prefix, so
  `NFAMatcher.matchPrefixes` runs the NFA once over the longest candidate and collects the
  matches at each token boundary. It stops as soon as no state is active. The results are
  identical (checked by a randomized test against matching each prefix separately), and the
  work per query drops by an order of magnitude.
- **Match-time limits**, counted in a `MatchBudget` that is created per `replace` call (not
  shared, so rewriters stay thread-safe):
  - `maxActiveStates` (10,000): the size of the active-state set at any step;
  - `maxMatchWork` (5,000,000; lowered to 2,000,000 by [ADR-0010](0010-shared-states-in-regexmap.md)): the
    total number of active states created in one `replace` call;
  - `maxCandidateLength` (1,024): longer candidates are not matched.

  The defaults come from `RegexLimitsCalibration`, which uses synthetic rule sets where 10% of
  the rules start with `.*` and 10% with `[a-z]+`, and 2,020 queries of 1–30 tokens:

  | rules | p99 work | max work | peak active states | p99 ms | max ms |
  |---|---|---|---|---|---|
  | 100 | 17k | 137k | 110 | 4 | 26 |
  | 1,000 | 171k | 1.34M | 1,100 | 162 | 278 |
  | 5,000 | 823k | 6.7M | 5,500 | 343 | 1,556 |

  Adversarial queries against `(a*)(a*)(a*)` cost about 450–750 ns per work unit. With the
  defaults, the worst measured adversarial query takes about 2.5 s; a single 400-character
  token stops after about 160 ms. Without limits, such queries took 36 s for one 400-character
  token, and much longer for longer input. `maxMatchWork` is set so that realistic rule sets stay
  well below it: 4× headroom over the worst query of the 1,000-rule set, and 6× over the p99 of
  the 5,000-rule set. A worst case of 50 ms is not reachable, because legitimate queries against
  large rule sets already cost more. Almost
  all of that legitimate cost comes from rules with a leading `.*` or `(.*)`: without them, the
  maximum for 1,000 rules falls from 1.33M to 14k work units. Sharing such a leading loop across
  rules is left to a follow-up change. That change cuts legitimate work by about 20× and can
  then lower `maxMatchWork`, which also lowers the cost of an adversarial query.
- **`onLimit`.**
  - `SKIP` (the default): a hit on the active-state or the work limit means that no replacement
    is applied to the query, and no partial matches are used. An over-long candidate is skipped
    on its own, so that the rest of the query can still be rewritten.
  - `FAIL`: throws `RegexLimitExceededException`, an `IllegalArgumentException`, so that engines
    report a client error.
- **Hits are never silent.** Under either setting, every hit increments a per-limit `LongAdder`,
  readable through `RegexReplaceRewriterFactory.getLimitHitCount(...)`. When info logging is
  enabled, the hit also adds an `ActionLog` entry (`regex_replace limit exceeded: <limit>=<value>`).
  To make this possible, `RegexReplaceRewriter` now passes its per-request action log list to
  `RegexReplacing.replace(CharSequence, List<ActionLog>)`. Before, the list was created but
  never filled, so `regex_replace` also gains info logging for its replacements.
- The former constants `MAX_MATCH_SPAN_TOKENS` (32) and `MAX_REPLACEMENT_DEPTH` (256) became the
  `RegexLimits` fields `maxMatchSpanTokens` and `maxReplacementDepth`, with the same defaults.

## Consequences

- Rules that exceed a compile-time limit now fail the rewriter configuration with a message that
  names the rule and the limit. Before, they could exhaust the heap.
- Queries that would make matching expensive are no longer rewritten by `regex_replace` (under
  `SKIP`), or fail (under `FAIL`). Engines can raise the limits if their rule sets need it.
- Under the default `maxActiveStates`, a rewriter supports up to about that many rules whose
  first character can't be merged into the shared start state. For every start token, the
  initial active-state set contains about one state per rule.
- Rule sets with thousands of rules that start with `.*`/`(.*)` can hit `maxMatchWork` on long
  queries. The 5,000-rule calibration set stays below the limit at p99 but not for its longest
  (30-token) queries, which need up to 6.7M work units. Integrations with such rule sets should raise the limit until the follow-up change
  lands. (It did: [ADR-0010](0010-shared-states-in-regexmap.md) brings these queries down to
  under 300k work units.)
- Not addressed here: the cause of the polynomial growth, that is, deduplicating active states
  per NFA state and leftmost-first priority (Pike VM style). The limits bound its effect.
  [ADR-0009](0009-leftmost-first-submatch-matching.md) removes the cause; the limits stay as a
  safety net.

## References

- `querqy-core/src/main/java/querqy/regex/RegexLimits.java`
- `querqy-core/src/test/java/querqy/regex/RegexLimitsCalibration.java` (manual calibration run)
