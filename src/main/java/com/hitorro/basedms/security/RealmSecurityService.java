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

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.VersionableObject;
import org.hibernate.query.Query;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Today's realm semantics, in one place: an object is visible when it has no realm, when its realm is the principal's
 * realm, or when the principal is an admin. An anonymous principal sees nothing. Write and delete use the same rule
 * in this phase. Objects that are not versionable (they have no realm) are not restricted here; {@link Content} is
 * judged by its owner.
 *
 * @deprecated since 4.3.0 {@code DMSRealmSecurityModel} uses {@link AclSecurityService}, which applies this rule to
 * objects without an ACL. The query rewriting in {@link #applyReadFilter} is no longer called by the session (the
 * visibility condition is the {@code dmsAccess} Hibernate filter); it is kept for one release for source compatibility.
 */
@Deprecated
public final class RealmSecurityService implements SecurityService {
    /** A select item that is a bare alias: an entity, which the result post-filter judges. */
    private static final java.util.regex.Pattern BareAlias = java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final java.util.regex.Pattern Word = java.util.regex.Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)(\\s*[.(])?");
    /** Words in a select expression that are not alias references. Anything else must be the root alias. */
    private static final Set<String> SelectKeywords = Set.of("distinct", "as", "and", "or", "not", "null", "is", "case",
            "when", "then", "else", "end", "true", "false", "in");

    public static final RealmSecurityService INSTANCE = new RealmSecurityService();
    static final String RealmParameter = "__secRealm";

    private RealmSecurityService() {
    }

    public boolean canRead(DMSPrincipal principal, Object object) {
        if (principal == null || principal.isAnonymous()) {
            return false;
        }
        if (principal.isAdmin()) {
            return true;
        }
        if (object instanceof VersionableObject vo) {
            return vo.getRealm() == null || Objects.equals(vo.getRealm(), principal.realm());
        }
        if (object instanceof Content) {
            // the caller must supply the owner; without it a content is admin-only
            return false;
        }
        if (object instanceof com.hitorro.base.objects.ApiToken) {
            // tokens have no realm: through a plain query they are administrator-only (owners use ApiToken.forUser)
            return false;
        }
        return true;
    }

    /**
     * With a join or a second root, is every select item either a bare alias (an entity: post-filtered) or an
     * expression that refers to the root alias only (the root carries the predicate)? Fails closed: quotes, comments,
     * parameters and unknown words make it false.
     */
    static boolean selectIsSafeWithJoins(String selectClause, String rootAlias) {
        String sel = selectClause.trim();
        if (!sel.regionMatches(true, 0, "select", 0, 6) || (sel.length() > 6 && !Character.isWhitespace(sel.charAt(6)))) {
            return false;
        }
        sel = sel.substring(6).trim();
        if (sel.regionMatches(true, 0, "distinct", 0, 8) && sel.length() > 8 && Character.isWhitespace(sel.charAt(8))) {
            sel = sel.substring(8).trim();
        }
        if (sel.isEmpty() || sel.matches("(?s).*(['\"`:?;\\\\]|--|/\\*|//).*")) {
            return false;
        }
        int depth = 0, start = 0;
        List<String> items = new java.util.ArrayList<>();
        for (int i = 0; i < sel.length(); i++) {
            char c = sel.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == ',' && depth == 0) {
                items.add(sel.substring(start, i).trim());
                start = i + 1;
            }
        }
        items.add(sel.substring(start).trim());
        for (String item : items) {
            if (BareAlias.matcher(item).matches()) {
                continue;
            }
            java.util.regex.Matcher m = Word.matcher(item);
            boolean afterAs = false;
            while (m.find()) {
                if (m.start() > 0 && (Character.isLetterOrDigit(item.charAt(m.start() - 1)) || item.charAt(m.start() - 1) == '_'
                        || item.charAt(m.start() - 1) == '.')) {
                    continue; // part of a path (s.name) or a number: judged by its first segment
                }
                String w = m.group(1);
                String after = m.group(2) == null ? "" : m.group(2).trim();
                if (afterAs) {
                    afterAs = false;
                    if (after.isEmpty()) {
                        continue; // the result alias in "expr as name"
                    }
                }
                if (w.equalsIgnoreCase("as")) {
                    afterAs = true;
                    continue;
                }
                if (after.equals("(")) {
                    continue; // a function name
                }
                if (w.equals(rootAlias) || SelectKeywords.contains(w.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                return false;
            }
        }
        return true;
    }

    public boolean canWrite(DMSPrincipal principal, Object object) {
        return canRead(principal, object);
    }

    public boolean canDelete(DMSPrincipal principal, Object object) {
        return canRead(principal, object);
    }

    public boolean canRead(DMSPrincipal principal, Content content, VersionableObject owner) {
        if (principal == null || principal.isAnonymous()) {
            return false;
        }
        if (principal.isAdmin()) {
            return true;
        }
        return owner != null && canRead(principal, owner);
    }

    public String applyReadFilter(String hql, String rootAlias, DMSPrincipal principal) {
        return applyReadFilter(hql, rootAlias, principal, e -> true);
    }

    @Override
    public String applyReadFilter(String hql, String rootAlias, DMSPrincipal principal,
                                  java.util.function.Predicate<String> hasRealm) {
        if (principal != null && !principal.isAnonymous() && principal.isAdmin()) {
            return hql;
        }
        HqlClauses.Analysis a = HqlClauses.analyse(hql);
        if (a.malformed()) {
            throw new SecurityException("query cannot be secured, it is not well formed (parentheses, quotes, comments): " + hql);
        }
        if (a.unsupported()) {
            throw new SecurityException("query cannot be secured, it uses a set operation (union/intersect/except), a "
                    + "with clause, has no from clause or its from clause does not start with an entity: " + hql);
        }
        if (a.joins() && a.from() > 0 && !selectIsSafeWithJoins(hql.substring(0, a.from()), a.rootAlias())) {
            // The predicate goes on the root only; other roots and joins are covered by the result post-filter, which
            // can only judge entities. A scalar, path or aggregate of a joined entity would escape it.
            throw new SecurityException("query cannot be secured: with a join or a second root, select entity aliases "
                    + "or expressions of the root alias only: " + hql);
        }
        if (a.rootEntity() != null && !hasRealm.test(a.rootEntity())) {
            return hql;
        }
        String alias = rootAlias != null ? rootAlias : a.rootAlias();
        if (alias == null && a.joins()) {
            throw new SecurityException("query cannot be secured, give the root entity an alias: " + hql);
        }
        String prefix = alias == null ? "" : alias + ".";
        String predicate;
        if (principal == null || principal.isAnonymous()) {
            predicate = "1 = 0";
        } else if (principal.realm() == null) {
            predicate = prefix + "realm is null";
        } else {
            predicate = "(" + prefix + "realm = :" + RealmParameter + " or " + prefix + "realm is null)";
        }
        return HqlClauses.addWhere(hql, predicate);
    }

    public void bind(Query<?> query, DMSPrincipal principal) {
        if (principal == null || principal.isAnonymous() || principal.isAdmin() || principal.realm() == null) {
            return;
        }
        boolean present = query.getParameters().stream().anyMatch(p -> RealmParameter.equals(p.getName()));
        if (present) {
            query.setParameter(RealmParameter, principal.realm());
        }
    }
}
