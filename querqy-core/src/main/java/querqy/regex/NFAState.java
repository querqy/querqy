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


import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class NFAState<T> {

    public record GroupStart(int group) { }

    public record GroupEnd(int group) {}


    // TODO: create these collections on demand only?

    // All transition collections keep insertion order: the NFAMatcher explores transitions in this order, which
    // defines the priority of alternative paths (greedy quantifiers, left-to-right alternatives). See NFACompiler.

    // literal character transitions
    public final Map<Character, Set<NFAState<T>>> charTransitions = new HashMap<>();

    public final Set<CharClassTransition<T>> charClassTransitions = new LinkedHashSet<>();


    // group starts / ends. These do not consume input. We're using them to index group matches.
    public final List<GroupStart> groupStarts = new ArrayList<>();
    public final List<GroupEnd> groupEnds = new ArrayList<>();

    // epsilon transitions
    public final Set<NFAState<T>> epsilonTransitions = new LinkedHashSet<>();

    // filled later when combining regexes
    public final Set<RegexEntry<T>> accepting = new HashSet<>();


    public void addCharTransition(final char c, final NFAState<T> target) {
        charTransitions.computeIfAbsent(c, k -> new LinkedHashSet<>()).add(target);
    }

    public void addCharTransitions(final char c, final Set<NFAState<T>> target) {
        charTransitions.computeIfAbsent(c, k -> new LinkedHashSet<>()).addAll(target);
    }

    public void addCharClassTransition(final CharClassTransition<T> transition) {
        charClassTransitions.add(transition);
    }

    public void addEpsilon(final NFAState<T> target) {
        epsilonTransitions.add(target);
    }

    public void addGroupStart(final int group) {
        groupStarts.add(new GroupStart(group));
    }

    public void addGroupStart(final GroupStart gs) {
        groupStarts.add(gs);
    }

    public void addGroupEnd(final int group) {
        groupEnds.add(new GroupEnd(group));
    }

    public void addGroupEnd(final GroupEnd ge) {
        groupEnds.add(ge);
    }


}

