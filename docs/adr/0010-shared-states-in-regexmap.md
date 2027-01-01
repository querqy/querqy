# ADR-0010: Share leading loops and literal prefixes across patterns in `RegexMap`

- **Status:** Accepted
- **Date:** 2027-01-01
- **Area:** Querqy core — `querqy.regex`
- **Relates to:** querqy/querqy#1180, branch `issue1180-shared-leading-loop`;
  [ADR-0008](0008-regex-replace-resource-limits.md), [ADR-0009](0009-leftmost-first-submatch-matching.md)

## Context

`RegexMap` compiles all `regex_replace` rules into one NFA and matches them in a single pass per
start token (ADR-0008), keeping one thread per NFA state (ADR-0009). It merges the rules' start
states into one shared start state, so that an input character only reaches the rules that can
start with it.

That left two sources of work that grow with the number of rules:

- **Leading loops.** A rule that starts with `.*`, `.+`, `(.*)` or `(.+)` can't be merged at the
  start: it keeps its own loop, active at every position of every candidate. In
  `RegexLimitsCalibration`, where 10% of the rules start with `.*`, these rules caused about 95%
  of the work (1,000 rules: 1.34M work units for the most expensive query, 14k without them).
  A leading `(.*)` costs the same.
- **Literal prefixes.** The shared start state indexes rules by their first character only.
  After it, every rule that starts with that character has its own thread. Rules that share a
  word (`pixel1`, `pixel2`, …) all stay active until the word ends, and rules like
  `(.*) word1`, `(.*) word2`, … all start a thread at every space.

ADR-0008 set `maxMatchWork` to 5M because legitimate queries against large rule sets needed that
much. The limit also bounds the worst case, at about 100–350 ns per work unit.

## Decision

- **Shared leading loops.** `RegexMap.put` recognizes a leading `.*` or `.+`, possibly as the only
  content of a capture group without quantifier. Each form is compiled once, keyed by the form
  and the group number (`.*`, `.+`, `1(.*)`, `1(.+)`), and linked from the shared start state.
  The loop's accepting states lead to an exit state, after their loop-back transitions, so the
  loop stays greedy. Each rule's remainder is attached to the exit state: its start state is
  merged into the exit state if it has no group markers, doesn't accept and isn't reached again
  from within the rule; otherwise the exit state links to it. The exit state is reached at many
  positions, so a group marker on the remainder's start can't be kept in the `RegexEntry`, as it
  is for the shared start state (ADR-0009).
- **Literal-prefix trie.** When a rule's start state is merged into a shared state (the start
  state or a loop's exit state), a literal transition to a single state that has no group
  markers and doesn't accept goes to a trie node instead: a new state that the shared state
  reaches by that character, shared by all rules that continue with it. The rule's state is
  merged into the trie node in the same way, recursively, skipping states that only lead on to
  one other state (concatenation leaves such states between characters). Only transitions are
  copied: states that other states lead to keep their transitions.
- **Why captures don't change.** Trie nodes and shared loops have no group markers of their own
  apart from the loop's group, which is the same group in every rule that shares the loop.
  Threads reach a trie node only from its parent, and at each position at most one thread is on
  a shared state, so all threads that share states share their captures. Each rule contributes
  at most one state to a trie node, and its transitions keep their order, so the priority of the
  rule's own paths, and with it the leftmost-first captures, stay the same. Copying states
  preserves the language and the priority order of an NFA.
- **Accounting.** A shared loop counts once against `maxStatesTotal` (its states plus the exit
  state). Trie nodes are not counted: each replaces at least one of the rule's states, which are
  counted.
- **`maxMatchWork` default lowered from 5M to 2M.** It stays well above legitimate cost (see
  below) and halves the worst case the limit allows, to roughly 0.2–0.7 s.
- A package-private constructor switches all sharing off. Tests use it to compare matching with
  and without sharing; `RegexLimitsCalibration` uses it with `-Dshare=false`.

## Consequences

- `RegexLimitsCalibration`, most expensive query / p99 per rule set, without and with sharing.
  Half of the rule sets have the 10% wildcard rules as `.*word`, half as `(.*) word`:

  | rules | head | max work | p99 work | max ms |
  |-------|------|----------|----------|--------|
  | 1,000 | `.*` | 1.34M → 71k | 171k → 23k | 124 → 7 |
  | 5,000 | `.*` | 6.7M → 288k | 823k → 110k | 589 → 27 |
  | 1,000 | `(.*) ` | 1.44M → 72k | 172k → 22k | 129 → 7 |
  | 5,000 | `(.*) ` | 6.9M → 277k | 884k → 110k | 690 → 27 |

  Sharing the leading loop alone gave 113k (1,000 rules, `.*`) and 849k (5,000 rules, `(.*) `);
  the trie brought both down to the numbers above.
- With the 2M default, the largest calibration set has about 7× headroom, the 1,000-rule set
  about 28×.
- What still grows with the number of rules: rules that start with a character class, like
  `[a-z]+ word`, aren't shared, because character classes can't be compared. In the calibration
  they dominate the peak number of active states (about 800 for 1,000 rules).
- A rule whose remainder after a shared loop starts with a group, like `(.*)(\d+)`, is linked
  from the exit state instead of merged, so it gets a thread at every position, as before.
- `RegexMapSharingTest` checks that sharing changes no match or capture, against `RegexMap`
  without sharing and against java.util.regex, on random rule sets with shared loops and
  literal prefixes.

## References

- `querqy-core/src/main/java/querqy/regex/RegexMap.java`
- `querqy-core/src/test/java/querqy/regex/RegexMapSharingTest.java`
- `querqy-core/src/test/java/querqy/regex/RegexLimitsCalibration.java`
