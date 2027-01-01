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

- **Leading loops.** A rule that starts with a loop over a character class, like `.*`, `(.*)`,
  `[a-z]+` or `(\d+)`, can't be merged at the start: it keeps its own loop, active at every
  position of every candidate. In `RegexLimitsCalibration`, where 10% of the rules start with
  `.*`, these rules caused about 95% of the work (1,000 rules: 1.34M work units for the most
  expensive query, 14k without them). A leading `(.*)` costs the same. Rules like `[a-z]+ word`
  or `([0-9]+) ?(gb|tb)` kept their own loops in the same way.
- **Literal prefixes.** The shared start state indexes rules by their first character only.
  After it, every rule that starts with that character has its own thread. Rules that share a
  word (`pixel1`, `pixel2`, …) all stay active until the word ends, and rules like
  `(.*) word1`, `(.*) word2`, … all start a thread at every space.

ADR-0008 set `maxMatchWork` to 5M because legitimate queries against large rule sets needed that
much. The limit also bounds the worst case, at about 100–350 ns per work unit.

## Decision

- **Shared leading loops.** `RegexMap.put` recognizes a leading `C*` or `C+` for a character
  class `C` (including `.` and `\d`), possibly as the only content of a capture group without
  quantifier. Each form is compiled once, keyed by the characters of the class, the quantifier
  and the group number, and linked from the shared start state.
- **Canonical character classes.** To recognize equal classes, each class gets a key: the
  characters it matches as sorted, merged ranges, computed from the parsed class (union,
  intersections, negation). `[a-zA-Z0-9]` and `[0-9A-Za-z]` get the same key, and `.` is the
  full range. `\d` matches Unicode digits, so it has a key of its own and doesn't equal
  `[0-9]`. A test checks the ranges against the class's predicate for every character.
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
  below) and lowers the worst case the limit allows to roughly 0.2–0.7 s.
- A package-private constructor switches all sharing off. Tests use it to compare matching with
  and without sharing; `RegexLimitsCalibration` uses it with `-Dshare=false`.

## Consequences

- `RegexLimitsCalibration`, most expensive query / p99 per rule set, without and with sharing.
  Each rule set has 10% rules with a leading wildcard (`.*word`, or `(.*) word` in the second
  half of the table), 10% `[a-z]+ word` and 10% `([0-9]+) ?(gb|tb|word)`:

  | rules | head | max work | p99 work | max ms |
  |-------|------|----------|----------|--------|
  | 1,000 | `.*` | 1.34M → 18k | 171k → 10k | 96 → 2.8 |
  | 5,000 | `.*` | 6.7M → 41k | 823k → 32k | 605 → 11 |
  | 1,000 | `(.*) ` | 1.44M → 17k | 172k → 10k | 118 → 2.5 |
  | 5,000 | `(.*) ` | 6.9M → 44k | 884k → 32k | 685 → 8 |

  Step by step, for the most expensive query of 1,000 rules with `.*`: sharing `.*`/`(.*)` only
  gave 113k, adding the trie 71k, and sharing all class loops 18k.
- With the 2M default, the largest calibration set has about 45× headroom.
- What still grows with the number of rules: after a shared loop, a remainder that doesn't start
  with a literal character can't go into the trie. `([0-9]+) ?(gb|tb|word)` shares the
  `([0-9]+)` loop, but each rule's ` ?(…)` gets its own threads after every digit: about 5 per
  rule. The work stays low, but these threads count against `maxActiveStates`: about 2,000
  such rules would reach the default of 10,000. Sharing this would need a trie over pattern
  symbols rather than characters.
- A rule whose remainder after a shared loop starts with a group, like `(.*)(\d+)`, is linked
  from the exit state instead of merged, so it gets a thread at every position, as before.
- `CharClassSymbol` has a key now, so classes that the parser creates must provide one.
- `RegexMapSharingTest` checks that sharing changes no match or capture, against `RegexMap`
  without sharing and against java.util.regex, on random rule sets with shared loops and
  literal prefixes.

## References

- `querqy-core/src/main/java/querqy/regex/RegexMap.java`
- `querqy-core/src/test/java/querqy/regex/RegexMapSharingTest.java`
- `querqy-core/src/test/java/querqy/regex/CharacterClassTest.java`
- `querqy-core/src/test/java/querqy/regex/RegexLimitsCalibration.java`
