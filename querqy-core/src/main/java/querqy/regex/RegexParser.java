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
import querqy.regex.Symbol.AnyCharSymbol;
import querqy.regex.Symbol.AnyDigitSymbol;
import querqy.regex.Symbol.CharClassSymbol;
import querqy.regex.Symbol.CharSymbol;
import querqy.regex.Symbol.GroupSymbol;
import querqy.regex.RegexLimits.Limit;

import java.util.ArrayList;
import java.util.List;

public final class RegexParser {

    private final RegexLimits limits;
    private String input;
    private int pos;
    private int nextGroupIndex = 1;
    private int groupDepth = 0;

    public RegexParser() {
        this(RegexLimits.DEFAULTS);
    }

    public RegexParser(final RegexLimits limits) {
        this.limits = limits;
    }

    public List<Symbol> parse(final String regex) {
        return parse(regex, 1);
    }

    public List<Symbol> parse(final String regex, final int nextGroupIndex) {

        this.input = regex;
        this.pos = 0;
        this.nextGroupIndex = nextGroupIndex;
        this.groupDepth = 0;

        final List<Symbol> symbols = parseAlternation(false);// parseSequence(false);

        if (pos != input.length()) {
            throw error("Unexpected trailing input");
        }

        return symbols;
    }

    public int getGroupCount() {
        return nextGroupIndex - 1;
    }

    private List<Symbol> parseAlternation(boolean insideGroup) {
        final List<List<Symbol>> alternatives = new ArrayList<>();
        alternatives.add(parseSequence(insideGroup));

        while (pos < input.length() && input.charAt(pos) == '|') {
            pos++; // consume '|'
            alternatives.add(parseSequence(insideGroup));
        }

        if (alternatives.size() == 1) {
            return alternatives.getFirst();
        }

        return List.of(new AlternationSymbol(alternatives));
    }



    private List<Symbol> parseSequence(final boolean insideGroup) {
        final List<Symbol> symbols = new ArrayList<>();

        while (pos < input.length()) {
            final char c = input.charAt(pos);

            if (c == '|') {
                // end of this alternative - at top level too
                return symbols;
            }
            if (c == ')') {
                if (!insideGroup) {
                    throw error("Unmatched ')'");
                }
                return symbols;
            }

            symbols.add( parseAtom());
        }

        if (insideGroup) {
            throw error("Unclosed '('");
        }

        return symbols;
    }

    private Symbol parseAtom() {
        if (pos >= input.length()) {
            throw error("Unexpected end");
        }

        final char c = input.charAt(pos);
        final Symbol base;

        // group
        if (c == '(') {
            if (++groupDepth > limits.maxNestingDepth()) {
                throw limitError(Limit.MAX_NESTING_DEPTH, limits.maxNestingDepth(),
                        "Groups nested more than " + limits.maxNestingDepth() + " levels deep");
            }
            pos++; // consume '('
            int groupIndex = nextGroupIndex++;
            List<Symbol> children = parseAlternation(true);//parseSequence(true);
            pos++; // consume ')'
            groupDepth--;
            base =  new GroupSymbol(groupIndex, children);
        } else if (c == '.') {
            pos++;
            base = new AnyCharSymbol();
        } else if (c == '[') {
            base = parseCharClass();
        } else if (c == '\\') {
            base = parseEscaped();
        } else if (c == '+' || c == '*' || c == '?' || c == '{') {
            throw error("Quantifier without target");
        } else {
            pos++;
            base = new CharSymbol(c);
        }

        parseQuantifierIfAny(base);

        return base;
    }

    private Symbol parseCharClass() {
        int start = pos;
        int depth = 0;

        while (pos < input.length()) {
            final char c = input.charAt(pos++);
            if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
                if (depth == 0) {
                    break;
                }
            } else if (c == '\\') {
                pos++; // skip escaped char
            }
        }

        if (depth != 0) {
            throw new IllegalArgumentException("Unclosed character class");
        }

        final String classText = input.substring(start, pos);

        final CharacterClass cc = CharClassParser.parse(classText);
        return new CharClassSymbol(cc::matches, cc.canonicalKey());

    }
    private Symbol parseEscaped() {
        pos++; // skip '\'
        if (pos >= input.length()) throw error("Dangling escape");
        final char c = input.charAt(pos++);
        return switch (c) {
            case 'd' -> new AnyDigitSymbol();
            case '\\', '(', ')', '+', '?', '{', '}', '.', '*' -> new CharSymbol(c);
            default -> throw error("Illegal escape: \\" + c);
        };
    }

    // ---------- quantifiers ----------

    private void parseQuantifierIfAny(final Symbol s) {
        if (pos >= input.length()) return;

        final char c = input.charAt(pos);

        if (c == '+') {
            pos++;
            s.setQuantifier(1, Integer.MAX_VALUE);
        } else if (c == '*') {
            pos++;
            s.setQuantifier(0, Integer.MAX_VALUE);
        } else if (c == '?') {
            pos++;
            s.setQuantifier(0, 1);
        } else if (c == '{') {
            pos++;
            parseBoundedQuantifier(s);
        }
    }

    private void parseBoundedQuantifier(final Symbol s) {
        final int min = parseNumber();

        if (pos >= input.length()) {
            throw error("Unclosed '{'");
        }

        if (input.charAt(pos) == '}') {
            pos++;
            s.setQuantifier(min, min);
            return;
        }

        if (input.charAt(pos) != ',') {
            throw error("Expected ',' in quantifier");
        }

        pos++; // consume ','

        if (pos < input.length() && input.charAt(pos) == '}') {
            pos++;
            s.setQuantifier(min, Integer.MAX_VALUE);
            return;
        }

        final int max = parseNumber();

        if (pos >= input.length() || input.charAt(pos) != '}') {
            throw error("Unclosed '{'");
        }

        pos++; // consume '}'

        if (max < min) {
            throw error("max < min in quantifier");
        }

        s.setQuantifier(min, max);
    }

    private int parseNumber() {
        if (pos >= input.length() || !Character.isDigit(input.charAt(pos))) {
            throw error("Expected number");
        }

        final int start = pos;
        long n = 0;
        while (pos < input.length() && Character.isDigit(input.charAt(pos))) {
            n = n * 10 + (input.charAt(pos++) - '0');
            if (n > limits.maxRepetition()) {
                pos = start;
                throw limitError(Limit.MAX_REPETITION, limits.maxRepetition(),
                        "Repetition count greater than " + limits.maxRepetition());
            }
        }
        return (int) n;
    }

    private RegexLimitExceededException limitError(final Limit limit, final long value, final String msg) {
        return new RegexLimitExceededException(limit, value,
                msg + " at position " + pos + " (" + limit.getSettingName() + "=" + value + ")");
    }

    private IllegalArgumentException error(final String msg) {
        return new IllegalArgumentException(msg + " at position " + pos);
    }
}

