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

import java.util.Objects;

/**
 * Today's realm semantics, in one place: an object is visible when it has no realm, when its realm is the principal's
 * realm, or when the principal is an admin. An anonymous principal sees nothing. Write and delete use the same rule
 * in this phase. Objects that are not versionable (they have no realm) are not restricted here; {@link Content} is
 * judged by its owner.
 */
public final class RealmSecurityService implements SecurityService {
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
