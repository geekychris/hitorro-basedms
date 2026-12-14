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

import org.hibernate.Filter;
import org.hibernate.Session;

import java.util.List;

/**
 * The SQL of the {@code dmsAccess} Hibernate filter, in one place. A row of {@code versionable_object} is visible to a
 * principal when
 * <ul>
 *   <li>the session is open to it (an anonymous principal sees nothing),</li>
 *   <li>its realm is null or the principal's realm,</li>
 *   <li>it is not a {@code user_t} row, or it is the principal's own user row (credentials and identities of other
 *       users are never visible to ordinary sessions, whatever their ACL or realm),</li>
 *   <li>and it has no ACL (legacy row: the realm rule above is all that applies) or its ACL has an entry that matches
 *       the principal (user name, one of its roles, the owner, the world) with a level of BROWSE or more.</li>
 * </ul>
 * {@link AclSecurityService} implements the same rule in Java for objects loaded by id, which Hibernate filters do not
 * cover; {@code AccessFilterListingTest} (a generated matrix) keeps the two in step. Hibernate applies a filter to every reference of the
 * entity in a query, including subqueries and joins, which is why this replaced rewriting the HQL text.
 */
public final class AccessFilter {
    public static final String Name = "dmsAccess";
    public static final String ParamOpen = "open";
    public static final String ParamRealm = "realm";
    public static final String ParamName = "principalName";
    public static final String ParamRoles = "roles";
    /** Stands for "no role" so the {@code in (:roles)} list is never empty. No role entry may use this name. */
    public static final String NoRole = "!no-role!";

    /** The condition on {@code versionable_object} and its subclasses. */
    public static final String VersionableObjectCondition =
            "(:open = 1 and ({alias}.realm is null or {alias}.realm = :realm) and (not exists (select 1 from user_t ut where ut.system_id = {alias}.system_id) or exists (select 1 from user_t ut2 where ut2.system_id = {alias}.system_id and ut2.name = :principalName)) and ({alias}.acl_id is null or exists (select 1 from acl_entry e where e.acl_id = {alias}.acl_id and e.access_level >= 1 and (e.accessor_type = 'world' or (e.accessor_type = 'user' and e.accessor_name = :principalName) or (e.accessor_type = 'role' and e.accessor_name in (:roles)) or (e.accessor_type = 'owner' and ({alias}.owner_id in (select ou.system_id from user_t ou where ou.name = :principalName) or ({alias}.owner_id is null and {alias}.creator = :principalName)))))))";
    /** The condition on {@code Content}: judged by the objects that own it; a content nobody owns is not visible. */
    public static final String ContentCondition =
            "exists (select 1 from versionableobject_contents vc join versionable_object v on v.system_id = vc.system_id where vc.content_id = {alias}.system_id and (:open = 1 and (v.realm is null or v.realm = :realm) and (not exists (select 1 from user_t ut where ut.system_id = v.system_id) or exists (select 1 from user_t ut2 where ut2.system_id = v.system_id and ut2.name = :principalName)) and (v.acl_id is null or exists (select 1 from acl_entry e where e.acl_id = v.acl_id and e.access_level >= 1 and (e.accessor_type = 'world' or (e.accessor_type = 'user' and e.accessor_name = :principalName) or (e.accessor_type = 'role' and e.accessor_name in (:roles)) or (e.accessor_type = 'owner' and (v.owner_id in (select ou.system_id from user_t ou where ou.name = :principalName) or (v.owner_id is null and v.creator = :principalName))))))))";

    /** On the element collection {@code versionableobject_category}: a row is visible with its owning object. */
    public static final String VersionableObjectCategoryCondition =
            "exists (select 1 from versionable_object v where v.system_id = {alias}.system_id and (:open = 1 and (v.realm is null or v.realm = :realm) and (not exists (select 1 from user_t ut where ut.system_id = v.system_id) or exists (select 1 from user_t ut2 where ut2.system_id = v.system_id and ut2.name = :principalName)) and (v.acl_id is null or exists (select 1 from acl_entry e where e.acl_id = v.acl_id and e.access_level >= 1 and (e.accessor_type = 'world' or (e.accessor_type = 'user' and e.accessor_name = :principalName) or (e.accessor_type = 'role' and e.accessor_name in (:roles)) or (e.accessor_type = 'owner' and (v.owner_id in (select ou.system_id from user_t ou where ou.name = :principalName) or (v.owner_id is null and v.creator = :principalName))))))))";
    /** On the element collection {@code content_category}: a row is visible with the objects that own the content. */
    public static final String ContentCategoryCondition =
            "exists (select 1 from versionableobject_contents vc join versionable_object v on v.system_id = vc.system_id where vc.content_id = {alias}.system_id and (:open = 1 and (v.realm is null or v.realm = :realm) and (not exists (select 1 from user_t ut where ut.system_id = v.system_id) or exists (select 1 from user_t ut2 where ut2.system_id = v.system_id and ut2.name = :principalName)) and (v.acl_id is null or exists (select 1 from acl_entry e where e.acl_id = v.acl_id and e.access_level >= 1 and (e.accessor_type = 'world' or (e.accessor_type = 'user' and e.accessor_name = :principalName) or (e.accessor_type = 'role' and e.accessor_name in (:roles)) or (e.accessor_type = 'owner' and (v.owner_id in (select ou.system_id from user_t ou where ou.name = :principalName) or (v.owner_id is null and v.creator = :principalName))))))))";

    /** {@link #VersionableObjectCondition} for a many-to-many collection: Hibernate qualifies the bare columns itself. */
    public static final String CollectionVersionableObjectCondition =
            "(:open = 1 and (realm is null or realm = :realm) and (not exists (select 1 from user_t ut where ut.system_id = system_id) or exists (select 1 from user_t ut2 where ut2.system_id = system_id and ut2.name = :principalName)) and (acl_id is null or exists (select 1 from acl_entry e where e.acl_id = acl_id and e.access_level >= 1 and (e.accessor_type = 'world' or (e.accessor_type = 'user' and e.accessor_name = :principalName) or (e.accessor_type = 'role' and e.accessor_name in (:roles)) or (e.accessor_type = 'owner' and (owner_id in (select ou.system_id from user_t ou where ou.name = :principalName) or (owner_id is null and creator = :principalName)))))))";
    /** {@link #ContentCondition} for a many-to-many collection. */
    public static final String CollectionContentCondition =
            "exists (select 1 from versionableobject_contents vc join versionable_object v on v.system_id = vc.system_id where vc.content_id = system_id and (:open = 1 and (v.realm is null or v.realm = :realm) and (not exists (select 1 from user_t ut where ut.system_id = v.system_id) or exists (select 1 from user_t ut2 where ut2.system_id = v.system_id and ut2.name = :principalName)) and (v.acl_id is null or exists (select 1 from acl_entry e where e.acl_id = v.acl_id and e.access_level >= 1 and (e.accessor_type = 'world' or (e.accessor_type = 'user' and e.accessor_name = :principalName) or (e.accessor_type = 'role' and e.accessor_name in (:roles)) or (e.accessor_type = 'owner' and (v.owner_id in (select ou.system_id from user_t ou where ou.name = :principalName) or (v.owner_id is null and v.creator = :principalName))))))))";

    private AccessFilter() {
    }

    /**
     * Turn the filter on for a principal (or refresh its parameters).
     *
     * @param realm null means "objects without a realm only"
     * @param name  user name; null or empty means nobody
     * @param open  false for an anonymous principal: nothing is visible
     */
    public static void enable(Session session, boolean open, String realm, String name, java.util.Collection<String> roles) {
        Filter f = session.enableFilter(Name);
        f.setParameter(ParamOpen, open ? 1 : 0);
        f.setParameter(ParamRealm, realm == null ? "" : realm);
        f.setParameter(ParamName, name == null ? "" : name);
        List<String> r = roles == null || roles.isEmpty() ? List.of(NoRole) : List.copyOf(roles);
        f.setParameterList(ParamRoles, r);
    }

    public static void disable(Session session) {
        session.disableFilter(Name);
    }
}
