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

/**
 * The one place that decides who may see and change what. Everything that reads, lists or streams DMS data calls it:
 * GuidAccessor, the DMSSession query methods, Container queries, DMSQueryIterator, content reads and the servlet.
 * <p/>
 * Phase 1 keeps the realm rules ({@link RealmSecurityService}); later phases swap in ACLs behind the same interface.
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
     * Add this principal's visibility condition to an HQL query: a predicate on the root entity, inserted before
     * {@code group by / having / order by}, combined with an existing {@code where} by {@code and}. The condition
     * uses named parameters that {@link #bind(Query, DMSPrincipal)} sets, so values never enter the query text. HQL
     * cannot be rewritten once a Query exists, which is why this works on the string.
     *
     * @param hql       the query, with or without a select clause
     * @param rootAlias the alias of the root entity, or null to detect it (or use none if the query has none)
     */
    String applyReadFilter(String hql, String rootAlias, DMSPrincipal principal);

    /**
     * Entity-aware form used by {@code DMSSession.createQuery}: like {@link #applyReadFilter(String, String,
     * DMSPrincipal)}, but a root entity for which {@code hasRealm} is false (an entity without a realm column, such
     * as a token or a store) gets no predicate, because Hibernate would reject it. Such rows are still judged by
     * {@link #canRead(DMSPrincipal, Object)} on the way out. An implementation must throw {@link SecurityException}
     * for HQL it cannot rewrite safely (set operations, unbalanced text, an un-aliased root next to a join) rather
     * than return it unfiltered.
     *
     * @param hasRealm tells whether an entity name from the from clause has a realm to filter on
     */
    default String applyReadFilter(String hql, String rootAlias, DMSPrincipal principal,
                                   java.util.function.Predicate<String> hasRealm) {
        return applyReadFilter(hql, rootAlias, principal);
    }

    /**
     * Set the parameters {@link #applyReadFilter} introduced.
     */
    void bind(Query<?> query, DMSPrincipal principal);
}
