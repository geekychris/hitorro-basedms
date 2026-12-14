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

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.ExtendedPermit;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import org.hibernate.query.Query;

/**
 * The one place that decides who may see and change what. Everything that reads, lists or streams DMS data calls it:
 * GuidAccessor, the DMSSession query methods, Container queries, DMSQueryIterator, content reads and the servlet.
 * <p/>
 * Since 4.3.0 {@link AclSecurityService} decides by per-object ACLs ({@link RealmSecurityService} keeps the phase 1 realm
 * rules for reference).
 * A session whose security model is disabled uses {@link OpenSecurityService}.
 */
public interface SecurityService {
    boolean canRead(DMSPrincipal principal, Object object);

    boolean canWrite(DMSPrincipal principal, Object object);

    boolean canDelete(DMSPrincipal principal, Object object);

    /**
     * Content has no realm of its own: it is judged by the object that owns it. An ownerless content is for admins
     * only.
     *
     * @param owner the owning object, or null if there is none
     */
    boolean canRead(DMSPrincipal principal, Content content, VersionableObject owner);

    /**
     * The access level the principal has on an object: the maximum over the matching entries of its ACL (user, any of
     * its roles, owner, world); administrators and the system have DELETE. The default derives it from the three
     * {@code can*} methods.
     */
    default AclLevel effectiveLevel(DMSPrincipal principal, Object object) {
        if (canDelete(principal, object)) {
            return AclLevel.DELETE;
        }
        if (canWrite(principal, object)) {
            return AclLevel.WRITE;
        }
        return canRead(principal, object) ? AclLevel.READ : AclLevel.NONE;
    }

    default boolean has(DMSPrincipal principal, Object object, AclLevel level) {
        return effectiveLevel(principal, object).atLeast(level);
    }

    /** Does an entry that matches the principal carry this extended permit? Administrators have all of them. */
    default boolean hasPermit(DMSPrincipal principal, Object object, ExtendedPermit permit) {
        return principal != null && !principal.isAnonymous() && principal.isAdmin();
    }

    /**
     * @throws AccessDeniedException if the principal has less than {@code level} on the object
     */
    default void requireLevel(DMSPrincipal principal, Object object, AclLevel level) {
        if (!has(principal, object, level)) {
            throw new AccessDeniedException(level.name().toLowerCase(java.util.Locale.ROOT) + " access is required");
        }
    }

    /**
     * @deprecated since 4.3.0 the visibility condition is a Hibernate filter ({@link AccessFilter}) that Hibernate
     * applies to every reference of an entity in a query, so the HQL is no longer rewritten. Returns the query as is.
     */
    @Deprecated
    default String applyReadFilter(String hql, String rootAlias, DMSPrincipal principal) {
        return hql;
    }

    /**
     * @deprecated see {@link #applyReadFilter(String, String, DMSPrincipal)}; returns the query as is.
     */
    @Deprecated
    default String applyReadFilter(String hql, String rootAlias, DMSPrincipal principal,
                                   java.util.function.Predicate<String> hasRealm) {
        return hql;
    }

    /**
     * @deprecated nothing to bind any more, see {@link #applyReadFilter(String, String, DMSPrincipal)}
     */
    @Deprecated
    default void bind(Query<?> query, DMSPrincipal principal) {
    }
}
