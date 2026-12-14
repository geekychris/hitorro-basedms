/*
 * Copyright (c) 2006-2025 Chris Collins
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.hitorro.basedms.security;

import java.util.Locale;
import java.util.Set;

/**
 * Small HQL text helper for {@link SecurityService#applyReadFilter}: finds the top level clauses of a query (ignoring
 * parentheses and quoted strings) so a predicate can be put in the right place.
 */
final class HqlClauses {
    private static final Set<String> AliasStoppers = Set.of("join", "left", "right", "inner", "outer", "cross", "full",
            "where", "group", "order", "having", "limit", "offset", "fetch", "union", "with", "on");

    private HqlClauses() {
    }

    private record Positions(int from, int where, int whereEnd, int end) {
    }

    private static boolean wordAt(String lower, int i, String word) {
        int n = word.length();
        if (!lower.startsWith(word, i)) {
            return false;
        }
        boolean startOk = i == 0 || !isIdent(lower.charAt(i - 1));
        boolean endOk = i + n >= lower.length() || !isIdent(lower.charAt(i + n));
        return startOk && endOk;
    }

    private static boolean isIdent(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == ':';
    }

    private static Positions scan(String hql) {
        String lower = hql.toLowerCase(Locale.ROOT);
        int depth = 0;
        boolean quoted = false;
        int from = -1, where = -1, whereEnd = -1, end = -1;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (quoted) {
                if (c == '\'') {
                    if (i + 1 < lower.length() && lower.charAt(i + 1) == '\'') {
                        i++;
                    } else {
                        quoted = false;
                    }
                }
                continue;
            }
            if (c == '\'') {
                quoted = true;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (depth == 0 && Character.isLetter(c) && (i == 0 || !isIdent(lower.charAt(i - 1)))) {
                if (from < 0 && wordAt(lower, i, "from")) {
                    from = i;
                } else if (from >= 0 && where < 0 && end < 0 && wordAt(lower, i, "where")) {
                    where = i;
                    whereEnd = i + "where".length();
                } else if (from >= 0 && end < 0
                        && (wordAt(lower, i, "group") || wordAt(lower, i, "having") || wordAt(lower, i, "order")
                        || wordAt(lower, i, "limit") || wordAt(lower, i, "offset") || wordAt(lower, i, "fetch")
                        || wordAt(lower, i, "union"))) {
                    end = i;
                }
            }
        }
        return new Positions(from, where, whereEnd, end);
    }

    /**
     * Add a predicate with {@code and}: the existing where condition (if any) is parenthesised, so an {@code or}
     * inside it cannot break out of the restriction. The predicate goes before group by / having / order by.
     */
    static String addWhere(String hql, String predicate) {
        Positions p = scan(hql);
        int end = p.end() >= 0 ? p.end() : hql.length();
        String tail = hql.substring(end);
        if (p.where() >= 0) {
            String head = hql.substring(0, p.whereEnd());
            String cond = hql.substring(p.whereEnd(), end).strip();
            return head + " (" + cond + ") and (" + predicate + ")" + (tail.isEmpty() ? "" : " " + tail);
        }
        String head = hql.substring(0, end).stripTrailing();
        return head + " where " + predicate + (tail.isEmpty() ? "" : " " + tail);
    }

    /**
     * The alias of the root entity of the first from clause, or null if it has none.
     */
    static String rootAlias(String hql) {
        Positions p = scan(hql);
        if (p.from() < 0) {
            return null;
        }
        int i = p.from() + "from".length();
        String[] words = hql.substring(i).trim().split("[\\s,]+", 4);
        if (words.length < 2) {
            return null;
        }
        String next = words[1];
        if (next.equalsIgnoreCase("as") && words.length > 2) {
            next = words[2];
        }
        String lower = next.toLowerCase(Locale.ROOT);
        if (AliasStoppers.contains(lower) || !next.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            return null;
        }
        return next;
    }
}
