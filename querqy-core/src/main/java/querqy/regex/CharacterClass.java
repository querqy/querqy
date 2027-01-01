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
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class CharacterClass {

    record Range(char from, char to) {
        boolean contains(final char c) {
            return c >= from && c <= to;
        }
    }

    final Set<Character> singles = new HashSet<>();
    final List<Range> ranges = new ArrayList<>();
    final List<CharacterClass> intersections = new ArrayList<>();
    boolean negated = false;

    boolean matches(final char c) {
        boolean base = singles.contains(c) || ranges.stream().anyMatch(r -> r.contains(c));

        for (final CharacterClass cc: intersections) {
            base &= cc.matches(c);
        }

        return negated != base;
    }

    /**
     * @return A key that is equal for two classes if and only if they match the same characters, independent of how
     *         they are written
     */
    String canonicalKey() {
        return rangesKey(canonicalRanges());
    }

    static String rangesKey(final List<Range> canonicalRanges) {
        final StringBuilder sb = new StringBuilder("[");
        for (final Range range : canonicalRanges) {
            if (sb.length() > 1) {
                sb.append(',');
            }
            sb.append(Integer.toHexString(range.from())).append('-').append(Integer.toHexString(range.to()));
        }
        return sb.append(']').toString();
    }

    /**
     * @return The characters that this class matches (see {@link #matches(char)}), as sorted ranges that neither
     *         overlap nor touch
     */
    List<Range> canonicalRanges() {
        final List<Range> union = new ArrayList<>(ranges);
        for (final char c : singles) {
            union.add(new Range(c, c));
        }
        List<Range> result = normalize(union);
        for (final CharacterClass cc : intersections) {
            result = intersect(result, cc.canonicalRanges());
        }
        return negated ? complement(result) : result;
    }

    private static List<Range> normalize(final List<Range> ranges) {
        final List<Range> sorted = new ArrayList<>(ranges);
        sorted.sort(Comparator.comparingInt(Range::from));
        final List<Range> result = new ArrayList<>();
        for (final Range range : sorted) {
            if (!result.isEmpty() && range.from() <= result.getLast().to() + 1) {
                final Range last = result.removeLast();
                result.add(new Range(last.from(), (char) Math.max(last.to(), range.to())));
            } else {
                result.add(range);
            }
        }
        return result;
    }

    private static List<Range> intersect(final List<Range> a, final List<Range> b) {
        final List<Range> result = new ArrayList<>();
        int i = 0;
        int j = 0;
        while (i < a.size() && j < b.size()) {
            final char from = (char) Math.max(a.get(i).from(), b.get(j).from());
            final char to = (char) Math.min(a.get(i).to(), b.get(j).to());
            if (from <= to) {
                result.add(new Range(from, to));
            }
            if (a.get(i).to() < b.get(j).to()) {
                i++;
            } else {
                j++;
            }
        }
        return result;
    }

    private static List<Range> complement(final List<Range> ranges) {
        final List<Range> result = new ArrayList<>();
        int next = Character.MIN_VALUE;
        for (final Range range : ranges) {
            if (range.from() > next) {
                result.add(new Range((char) next, (char) (range.from() - 1)));
            }
            next = range.to() + 1;
        }
        if (next <= Character.MAX_VALUE) {
            result.add(new Range((char) next, Character.MAX_VALUE));
        }
        return result;
    }
}
