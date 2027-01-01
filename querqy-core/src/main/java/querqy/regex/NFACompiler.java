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

import querqy.regex.Symbol.AlternationSymbol;
import querqy.regex.Symbol.CharClassSymbol;
import querqy.regex.Symbol.CharSymbol;
import querqy.regex.Symbol.GroupSymbol;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

public final class NFACompiler<T> {

    public NFAFragment<T> compileSequence(final List<Symbol> symbols) {

        NFAFragment<T> fragment = null;

        for (final Symbol symbol: symbols) {
            final NFAFragment<T> piece = compileOne(symbol);
            fragment = concatenate(fragment, piece);
        }

        return (fragment == null) ? NFAFragment.empty() : fragment;
    }

    private NFAFragment<T> compileAlternation(final AlternationSymbol alt) {
        NFAState<T> start = new NFAState<>();
        final Set<NFAState<T>> accepts = new HashSet<>();

        for (final List<Symbol> branch: alt.alternatives) {
            final NFAFragment<T> frag = compileSequence(branch);
            start.addEpsilon(frag.start);
            accepts.addAll(frag.accepts);
        }

        return new NFAFragment<T>(start, accepts);
    }

    private NFAFragment<T> compileOne(final Symbol s) {
        if (s instanceof AlternationSymbol a) {
            return compileAlternation(a);
        }
        if (s.getMaxOccur() == 0) {
            // x{0} / x{0,0} matches the empty string only - don't build x at all
            return NFAFragment.empty();
        }
        return applyQuantifier(() -> makeBaseFragment(s), s.getMinOccur(), s.getMaxOccur());
    }

    private NFAFragment<T> makeBaseFragment(final Symbol s) {
        if (s instanceof GroupSymbol gs) {
            final NFAFragment<T> inner = compileSequence(gs.getChildren());
            attachGroupMarkers(inner, gs.getGroupIndex());
            return inner;
        }

        final NFAState<T> start = new NFAState<>();
        final NFAState<T> accept = new NFAState<>();

        if (s instanceof CharSymbol cs) {
            start.addCharTransition(cs.getValue(), accept);
        } else if (s instanceof CharClassSymbol cc) {
            start.charClassTransitions.add(new CharClassTransition<>(cc::matches, accept));
        }
        return new NFAFragment<>(start, Set.of(accept));
    }

    /**
     * Builds the repetition of a fragment. Every copy is a freshly built fragment, so that the states allocated
     * here are exactly the states reachable from the result (see {@link #estimateStates(List, long)}).
     *
     * @param base Builds a new copy of the fragment to repeat on every call
     * @param min The minimum number of occurrences
     * @param max The maximum number of occurrences, {@link Integer#MAX_VALUE} for unbounded. Must be &gt; 0.
     * @return The fragment
     */
    private NFAFragment<T> applyQuantifier(final Supplier<NFAFragment<T>> base, final int min, final int max) {
        if (min == 1 && max == 1) {
            return base.get();
        }

        NFAFragment<T> result;
        if (min == 0) {
            result = NFAFragment.empty();
        } else {
            result = null;
            for (int i = 0; i < min; i++) {
                result = concatenate(result, base.get());
            }
        }

        // optional part
        if (max == Integer.MAX_VALUE) {
            final NFAFragment<T> copy = base.get();

            for (final NFAState<T> a: result.accepts) {
                a.addEpsilon(copy.start);
            }
            for (final NFAState<T> a: copy.accepts) {
                a.addEpsilon(copy.start);
            }

            final Set<NFAState<T>> accepts = new HashSet<>();
            accepts.addAll(result.accepts);  // allow stopping at min
            accepts.addAll(copy.accepts);    // allow stopping after more

            return new NFAFragment<T>(result.start, accepts);

        }

        final Set<NFAState<T>> allAccepts = new HashSet<>(result.accepts);

        final int optional = max - min;
        NFAFragment<T> current = result;
        for (int i = 0; i < optional; i++) {
            final NFAFragment<T> copy = base.get();

            // allow skipping this repetition
            for (final NFAState<T> a: current.accepts) {
                a.addEpsilon(copy.start);
            }

            current = copy;
            allAccepts.addAll(copy.accepts);

            result = new NFAFragment<>(result.start, allAccepts);
        }

        return result;

    }

    /**
     * Computes the number of NFA states that {@link #compileSequence(List)} creates for the given symbols, without
     * creating them. All of them are reachable from the start state of the compiled fragment.
     *
     * @param symbols The parsed pattern
     * @param cap Stop computing once the number exceeds this value
     * @return The number of states, or a value greater than {@code cap} (possibly {@link Long#MAX_VALUE}) if the
     *         number exceeds {@code cap}
     */
    public static long estimateStates(final List<Symbol> symbols, final long cap) {
        if (symbols.isEmpty()) {
            return 1; // NFAFragment.empty()
        }
        long sum = 0;
        for (final Symbol symbol: symbols) {
            sum = saturatedAdd(sum, estimateOne(symbol, cap));
            if (sum > cap) {
                return sum;
            }
        }
        return sum;
    }

    private static long estimateOne(final Symbol s, final long cap) {
        if (s instanceof AlternationSymbol alt) {
            long sum = 1; // the alternation's own start state
            for (final List<Symbol> branch: alt.alternatives) {
                sum = saturatedAdd(sum, estimateStates(branch, cap));
                if (sum > cap) {
                    return sum;
                }
            }
            return sum;
        }

        final int min = s.getMinOccur();
        final int max = s.getMaxOccur();
        if (max == 0) {
            return 1;
        }

        final long base = (s instanceof GroupSymbol gs) ? estimateStates(gs.getChildren(), cap) : 2;
        if (base > cap) {
            return base;
        }

        final long copies;
        if (min == 1 && max == 1) {
            return base;
        } else if (min == 0) {
            copies = (max == Integer.MAX_VALUE) ? 1 : max;
            return saturatedAdd(1, saturatedMultiply(copies, base)); // 1 = the empty start fragment
        } else {
            copies = (long) min + ((max == Integer.MAX_VALUE) ? 1 : (long) max - min);
            return saturatedMultiply(copies, base);
        }
    }

    private static long saturatedAdd(final long a, final long b) {
        final long r = a + b;
        return (r < 0) ? Long.MAX_VALUE : r;
    }

    private static long saturatedMultiply(final long a, final long b) {
        return (a != 0 && b > Long.MAX_VALUE / a) ? Long.MAX_VALUE : a * b;
    }

    private static <T> void attachGroupMarkers(final NFAFragment<T> frag, final int groupIndex) {
        frag.start.addGroupStart(groupIndex);
        for (final NFAState<T> a: frag.accepts) {
            a.addGroupEnd(groupIndex);
        }
    }

    private static <T> NFAFragment<T> concatenate(final NFAFragment<T> a, final NFAFragment<T> b) {
        if (a == null) return b;
        for (final NFAState<T> as : a.accepts) as.addEpsilon(b.start);
        return new NFAFragment<>(a.start, b.accepts);
    }

}
