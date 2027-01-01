# ADR-0009: Leftmost-first submatch matching for `regex_replace` (Pike VM)

- **Status:** Accepted
- **Date:** 2027-01-01
- **Area:** Querqy core — `querqy.regex`, `querqy.rewriter.regexreplace`
- **Relates to:** querqy/querqy#1178, branch `issue1178-pike-vm`;
  [ADR-0008](0008-regex-replace-resource-limits.md)

## Context

`NFAMatcher` simulated the NFA of all `regex_replace` rules at once. An active state was an NFA
state plus its capture positions, and two active states were only merged if both were equal.
Each ambiguous capture group therefore multiplied the active states: `(a*)(a*)(a*)` on a token
of n characters kept O(n²) active states per position, O(n³) work overall. ADR-0008 added
limits that stop such queries, but a 400-character token still hit them, and legitimate queries
on large rule sets shared the same budget with the blow-up.

Which capture won, when several paths matched, was not defined either: capture variants of the
same rule were kept in a `HashSet` until the end, and one was picked in iteration order.

Three leftovers made the matcher harder to change:

- `RegexReplacing` registered each rule as `(` + rule + `)` and shifted group indexes by one.
  This dates from when rules were surrounded by "any words before/after" patterns and group 1
  located the match. Matching has since been anchored to token-aligned candidates, so group 0
  is the whole match. The wrapper also shifted error positions by one and used up one level of
  `maxNestingDepth`.
- `RegexMap.put(pattern, value, prefix, suffix)` backed those surrounding patterns. Nothing used
  it any more, and its suffix handling was wrong: a suffix thread reported a match from any
  state of the suffix NFA (rule `7` with suffix ` ab` matched `7` and `7 `, but not `7 ab`).
- Top-level alternation (`iphone|ipad`) only parsed because of the wrapper.

## Decision

- **Pike VM.** `NFAMatcher` keeps a list of threads (NFA state plus captures) in priority order,
  and at each position at most one thread per NFA state: the first to arrive. Threads on the same
  state have the same future, so dropping later arrivals loses no match. The work per input
  character is bounded by the NFA size, so matching is linear in the input length.
- **Priority is transition order.** `NFAState` keeps its transitions in insertion order
  (`LinkedHashSet`). `NFACompiler` already inserts them so that a quantifier tries "once more"
  before "stop" and alternatives go from left to right. `addThread` follows epsilon transitions
  depth-first in that order. For an accepting state, accepting is the lowest-priority option,
  since a greedy quantifier at the end of the pattern prefers to continue. So the acceptance is
  recorded after everything reachable from the state.
- **Set mode.** All rules are matched in one pass. For every rule that matches a candidate, the
  highest-priority accepting thread provides the captures. The result is the same as
  java.util.regex's for each rule on its own: greedy, leftmost-first. Rule priority in
  `RegexReplacing` (the later rule wins; weights are applied after matching) is unchanged.
- **Captures** are an immutable slot array (`Captures`). A group marker copies it only if it
  changes a slot, so threads share captures until they diverge.
- **Shared start state.** `RegexMap` merges the start states of patterns into one state where it
  can. The merged-away start state's group markers belong to that pattern only, so they now live
  in its `RegexEntry` and are applied when its matches are collected. Before, they were moved to
  the shared state and applied to all patterns. The wrapper group, which every rule started with,
  hid this.
- **Cleanup.** The wrapper is dropped (group numbers and `${n}` are unchanged for users), the
  parser accepts top-level alternation, and the prefix/suffix API is removed without deprecation.
  `RegexEntry` gets a rule id so that rules with the same value are kept apart.

## Consequences

- `(a*)(a*)(a*)` on a 200-character token costs about 2,200 work units and 0.3 ms, instead of
  2.8M work units and 2.3 s. Peak active states stay at 8, independent of the input length.
- Realistic rule sets cost the same number of work units as before: their rules rarely have
  ambiguous captures. Latency drops about 2.5–3× because captures are no longer copied as two
  `HashMap`s per step. Calibration (same rule sets and queries as ADR-0008):

  | rules | p99 work | max work | p99 ms before → after | max ms before → after |
  |-------|----------|----------|-----------------------|-----------------------|
  | 100   | 17k      | 137k     | 4.5 → 1.9             | 25 → 8                |
  | 1,000 | 171k     | 1.34M    | 37 → 13               | 278 → 90              |
  | 5,000 | 823k     | 6.7M     | 197 → 85              | 1,595 → 582           |

- The `RegexLimits` defaults stay. `maxActiveStates` and `maxMatchWork` are now a safety net for
  very large rule sets rather than for pathological patterns. Their cost is dominated by rules
  with a leading `.*`/`(.*)`, which a follow-up change shares across rules; after that,
  `maxMatchWork` can be lowered.
- When a rule can match a candidate in several ways, the captures are now well-defined (greedy,
  leftmost-first) instead of depending on `HashSet` iteration order.
- A capture group that didn't take part in the match is absent from the result (replaced by an
  empty string in `regex_replace`). This is unchanged.
- `RegexMap.put(String, T, String, String)` is removed. Nothing in the Querqy integrations used it.
- `RegexDifferentialTest` compares `RegexMap` with java.util.regex on random patterns and inputs.
  Captures of groups nested inside a quantified group are excluded there, because java.util.regex
  reports some of them from an earlier iteration or from an abandoned alternative. A separate test
  checks these against the standard semantics (the last iteration wins).

## References

- `querqy-core/src/main/java/querqy/regex/NFAMatcher.java`
- `querqy-core/src/test/java/querqy/regex/RegexDifferentialTest.java`
- `querqy-core/src/test/java/querqy/regex/RegexLimitsCalibration.java`
- Russ Cox, "Regular Expression Matching: the Virtual Machine Approach",
  https://swtch.com/~rsc/regexp/regexp2.html
