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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Small HQL text helper for {@link SecurityService#applyReadFilter}: tokenises a query (skipping comments, string
 * literals and quoted identifiers, tracking parentheses) so the top level clauses can be found and a predicate put in
 * the right place.
 *
 * <p>It is a scanner, not a parser, so it fails closed: {@link Analysis#unsupported()} (set operations, a leading
 * {@code with}, a from clause that does not start with an entity) and {@link Analysis#malformed()} (unbalanced
 * parentheses, unterminated quotes or comments, a backslash inside a quote, which Hibernate may read as an escape) tell the
 * caller that the text cannot be rewritten safely. Unbalanced parentheses matter: the existing where condition is
 * wrapped in parentheses, so a stray {@code )} in it could otherwise end the wrapper early.
 *
 * @deprecated since 4.3.0 queries are no longer rewritten (the visibility condition is a Hibernate filter). Kept for
 * one release for source compatibility and removed in 4.4.
 */
@Deprecated
public final class HqlClauses {
    private static final Set<String> AliasStoppers = Set.of("join", "left", "right", "inner", "outer", "cross", "full",
            "natural", "where", "group", "order", "having", "limit", "offset", "fetch", "union", "intersect", "except",
            "with", "on", "as");
    private static final Set<String> SetOperations = Set.of("union", "intersect", "except");
    private static final Set<String> Terminators = Set.of("group", "having", "order", "limit", "offset", "fetch");

    private HqlClauses() {
    }

    /**
     * What the scanner found. Offsets are -1 when absent.
     *
     * @param from           offset of the first top level {@code from}
     * @param where          offset of the top level {@code where}
     * @param whereEnd       offset just after that {@code where}
     * @param end            offset where group by / having / order by / limit / offset / fetch starts (or -1)
     * @param rootEntity     the entity name after {@code from}, null if there is none
     * @param rootAlias      its alias, null if it has none
     * @param joins          true if the from clause has a join or a second root (a comma)
     * @param setOperation   a top level union / intersect / except
     * @param unsupported    set operation, leading with clause, or a from clause that is not an entity
     * @param malformed      the text is not well formed enough to rewrite
     * @param commentBeforeInsert the text before the insertion point (where, or the terminator, or the end) ends in a
     *                       line comment: an inserted fragment must then start on a new line
     */
    public record Analysis(int from, int where, int whereEnd, int end, String rootEntity, String rootAlias,
                           boolean joins, boolean setOperation, boolean unsupported, boolean malformed,
                           boolean commentBeforeInsert) {
    }

    private record Token(String text, int start, int end, boolean word, int depth) {
    }

    private static boolean isIdent(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == ':' || c == '$' || c == '?';
    }

    /** Result of tokenising: the tokens that matter and the problems found. */
    private record Lexed(List<Token> tokens, boolean malformed, List<int[]> lineComments) {
    }

    private static Lexed lex(String hql) {
        List<Token> out = new ArrayList<>();
        boolean malformed = false;
        List<int[]> lineComments = new ArrayList<>();
        int depth = 0;
        int n = hql.length();
        int i = 0;
        while (i < n) {
            char c = hql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if ((c == '-' && i + 1 < n && hql.charAt(i + 1) == '-')
                    || (c == '/' && i + 1 < n && hql.charAt(i + 1) == '/')) {
                int nl = i;
                while (nl < n && hql.charAt(nl) != '\n' && hql.charAt(nl) != '\r') {
                    nl++;
                }
                lineComments.add(new int[]{i, nl});
                i = nl;
            } else if (c == '/' && i + 1 < n && hql.charAt(i + 1) == '*') {
                int close = hql.indexOf("*/", i + 2);
                if (close < 0) {
                    malformed = true;
                    i = n;
                } else {
                    i = close + 2;
                }
            } else if (c == '\'' || c == '"' || c == '`') {
                int start = i++;
                boolean closed = false;
                while (i < n) {
                    char d = hql.charAt(i);
                    if (d == '\\') {
                        // Hibernate may read this as an escape, the scanner would not: do not guess
                        malformed = true;
                    }
                    if (d == c) {
                        if (i + 1 < n && hql.charAt(i + 1) == c) {
                            i += 2;
                            continue;
                        }
                        closed = true;
                        i++;
                        break;
                    }
                    i++;
                }
                if (!closed) {
                    malformed = true;
                }
                out.add(new Token(hql.substring(start, i), start, i, false, depth));
            } else if (isIdent(c)) {
                int start = i;
                while (i < n && isIdent(hql.charAt(i))) {
                    i++;
                }
                out.add(new Token(hql.substring(start, i).toLowerCase(Locale.ROOT), start, i, true, depth));
            } else {
                if (c == '(') {
                    out.add(new Token("(", i, i + 1, false, depth));
                    depth++;
                } else if (c == ')') {
                    depth--;
                    if (depth < 0) {
                        malformed = true;
                        depth = 0;
                    }
                    out.add(new Token(")", i, i + 1, false, depth));
                } else {
                    out.add(new Token(String.valueOf(c), i, i + 1, false, depth));
                }
                i++;
            }
        }
        if (depth != 0) {
            malformed = true;
        }
        return new Lexed(out, malformed, lineComments);
    }

    public static Analysis analyse(String hql) {
        Lexed lx = lex(hql);
        List<Token> t = lx.tokens();
        int from = -1, fromTok = -1, where = -1, whereEnd = -1, end = -1;
        boolean joins = false, setOp = false, unsupported = false;
        for (int k = 0; k < t.size(); k++) {
            Token tok = t.get(k);
            if (tok.depth() != 0) {
                continue;
            }
            if (tok.word()) {
                String w = tok.text();
                if (SetOperations.contains(w)) {
                    setOp = true;
                    unsupported = true;
                } else if (from < 0 && w.equals("with")) {
                    unsupported = true;
                } else if (from < 0 && w.equals("from")) {
                    from = tok.start();
                    fromTok = k;
                } else if (from >= 0 && end < 0) {
                    boolean inFrom = where < 0;
                    if (w.equals("where") && where < 0) {
                        where = tok.start();
                        whereEnd = tok.end();
                    } else if (Terminators.contains(w) && !(w.equals("fetch") && k > 0 && t.get(k - 1).text().equals("join"))) {
                        end = tok.start();
                    } else if (inFrom && w.equals("join")) {
                        joins = true;
                    }
                }
            } else if (from >= 0 && end < 0 && where < 0 && tok.text().equals(",")) {
                joins = true;
            }
        }
        String entity = null;
        String alias = null;
        if (fromTok < 0) {
            unsupported = true;
        } else {
            Token e = fromTok + 1 < t.size() ? t.get(fromTok + 1) : null;
            if (e != null && e.word() && e.depth() == 0 && !AliasStoppers.contains(e.text())) {
                // keep the original case of the entity name
                entity = hql.substring(e.start(), e.end());
                int a = fromTok + 2;
                if (a < t.size() && t.get(a).word() && t.get(a).text().equals("as")) {
                    a++;
                }
                if (a < t.size() && t.get(a).word() && t.get(a).depth() == 0
                        && !AliasStoppers.contains(t.get(a).text()) && t.get(a).text().matches("[a-z_][a-z0-9_]*")) {
                    alias = hql.substring(t.get(a).start(), t.get(a).end());
                }
            } else {
                unsupported = true;
            }
        }
        int insertAt = (end >= 0 ? hql.substring(0, end) : hql).stripTrailing().length();
        boolean comment = false;
        for (int[] c : lx.lineComments()) {
            comment |= c[0] < insertAt && insertAt <= c[1];
        }
        return new Analysis(from, where, whereEnd, end, entity, alias, joins, setOp, unsupported, lx.malformed(),
                comment);
    }

    /**
     * Add a predicate with {@code and}: the existing where condition (if any) is parenthesised, so an {@code or}
     * inside it cannot break out of the restriction. The predicate goes before group by / having / order by. The
     * caller must have rejected {@link Analysis#malformed()} and {@link Analysis#unsupported()} text.
     */
    static String addWhere(String hql, String predicate) {
        Analysis p = analyse(hql);
        int end = p.end() >= 0 ? p.end() : hql.length();
        String tail = hql.substring(end);
        // after a line comment the inserted text must start on a new line, or the comment would swallow it
        String nl = p.commentBeforeInsert() ? "\n" : " ";
        if (p.where() >= 0) {
            String head = hql.substring(0, p.whereEnd());
            String cond = hql.substring(p.whereEnd(), end).strip();
            return head + " (" + cond + (p.commentBeforeInsert() ? "\n" : "") + ") and (" + predicate + ")"
                    + (tail.isEmpty() ? "" : " " + tail);
        }
        String head = hql.substring(0, end).stripTrailing();
        return head + nl + "where " + predicate + (tail.isEmpty() ? "" : " " + tail);
    }

    /** The alias of the root entity of the first from clause, or null if it has none. */
    public static String rootAlias(String hql) {
        return analyse(hql).rootAlias();
    }

    /** The entity named by the first from clause, or null. */
    public static String rootEntity(String hql) {
        return analyse(hql).rootEntity();
    }

    /** True if the query has a top level union, intersect or except. */
    public static boolean hasSetOperation(String hql) {
        return analyse(hql).setOperation();
    }
}
