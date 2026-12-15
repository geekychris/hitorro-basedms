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

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclEntry;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Container;
import com.hitorro.base.objects.ExtendedPermit;
import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.User;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.session.DMSSession;

import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;

/**
 * Creates and finds ACLs and decides which one a new object gets.
 *
 * <p>A new object takes (a reference to) the ACL of its owning container, else of the container with the lowest id
 * that has one, else the type default (a template called {@code default.<ClassName>}, looked for up the class
 * hierarchy), else the system default {@code sys.default} (the owner may do everything, the world nothing). It is a
 * reference taken at creation time, as in Documentum: changing the folder's ACL later does not change objects that are
 * already in it.
 */
public final class AclService {
    private AclService() {
    }

    /** What an entry should look like, for APIs that replace the entries of an ACL. */
    public record EntrySpec(AclEntry.AccessorType type, String name, AclLevel level, java.util.Set<ExtendedPermit> permits) {
    }

    public static Acl find(DMSSession session, String name) {
        return session.createUnsecuredQuery("from Acl a where a.name = :n", Acl.class).setParameter("n", name).uniqueResult();
    }

    public static Acl findById(DMSSession session, long id) {
        return session.createUnsecuredQuery("from Acl a where a.id = :i", Acl.class).setParameter("i", id).uniqueResult();
    }

    public static List<Acl> templates(DMSSession session) {
        return session.createUnsecuredQuery("from Acl a where a.isTemplate = true order by a.name", Acl.class).list();
    }

    /** Create an ACL. Anyone who is signed in may create an ACL for their own objects, only administrators a template. */
    public static Acl create(DMSSession session, String name, String description, boolean template, List<EntrySpec> entries) {
        DMSPrincipal p = session.getPrincipal();
        if (p.isAnonymous() && session.isSecurityOn()) {
            throw new com.hitorro.basedms.exceptions.AccessDeniedException("sign in to create an ACL");
        }
        if (template && session.isSecurityOn() && !p.isAdmin()) {
            throw new com.hitorro.basedms.exceptions.AccessDeniedException("only administrators create template ACLs");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("an ACL needs a name");
        }
        if (find(session, name) != null) {
            throw new IllegalArgumentException("an ACL called " + name + " exists");
        }
        Acl acl = new Acl(name, session.getUser(), description, template);
        for (EntrySpec e : entries == null ? List.<EntrySpec>of() : entries) {
            checkSpec(e);
            acl.addEntry(e.type(), e.name(), e.level(), e.permits());
        }
        session.persistSupport(acl);
        return acl;
    }

    /** Replace the entries of an ACL (administrators, or the ACL's owner). */
    public static void replaceEntries(DMSSession session, Acl acl, List<EntrySpec> entries) {
        DMSPrincipal p = session.getPrincipal();
        if (session.isSecurityOn() && !(p.isAdmin() || (acl.getOwner() != null && acl.getOwner().equals(p.userName())))) {
            throw new com.hitorro.basedms.exceptions.AccessDeniedException("only the owner of the ACL or an administrator changes it");
        }
        acl.getEntries().clear();
        for (EntrySpec e : entries) {
            checkSpec(e);
            acl.addEntry(e.type(), e.name(), e.level(), e.permits());
        }
    }

    private static void checkSpec(EntrySpec e) {
        if (e.type() == null || e.level() == null) {
            throw new IllegalArgumentException("an entry needs a type and a level");
        }
        if (AccessFilter.NoRole.equalsIgnoreCase(e.name())) {
            throw new IllegalArgumentException("that name is reserved");
        }
    }

    /** The two ACLs the system itself relies on, created on first use. */
    public static Acl ensureSystemDefault(DMSSession session) {
        Acl a = find(session, Acl.SystemDefault);
        if (a == null) {
            a = new Acl(Acl.SystemDefault, "system", "owner may do everything, the world nothing", true);
            a.addEntry(AclEntry.AccessorType.OWNER, null, AclLevel.DELETE, EnumSet.allOf(ExtendedPermit.class));
            a.addEntry(AclEntry.AccessorType.WORLD, null, AclLevel.NONE, EnumSet.noneOf(ExtendedPermit.class));
            session.persistSupport(a);
        }
        return a;
    }

    public static Acl ensureSystemUser(DMSSession session) {
        Acl a = find(session, Acl.SystemUser);
        if (a == null) {
            a = new Acl(Acl.SystemUser, "system", "a user is visible to itself and to administrators", true);
            a.addEntry(AclEntry.AccessorType.OWNER, null, AclLevel.WRITE, EnumSet.noneOf(ExtendedPermit.class));
            a.addEntry(AclEntry.AccessorType.WORLD, null, AclLevel.NONE, EnumSet.noneOf(ExtendedPermit.class));
            session.persistSupport(a);
        }
        return a;
    }

    /** Create the system ACLs (idempotent). */
    public static void ensureSystemAcls(DMSSession session) {
        ensureSystemDefault(session);
        ensureSystemUser(session);
    }

    /** The ACL a new object gets (the system default as the last resort). */
    public static Acl inheritFor(DMSSession session, VersionableObject vo) {
        return inheritFor(session, vo, true);
    }

    /**
     * @param systemDefaultFallback false: an object that matches no container and no type default gets no ACL (null)
     */
    public static Acl inheritFor(DMSSession session, VersionableObject vo, boolean systemDefaultFallback) {
        if (vo instanceof User) {
            return systemDefaultFallback ? ensureSystemUser(session) : null;
        }
        Acl a = null;
        Container oc = vo.getOwningContainer();
        if (oc != null) {
            a = oc.getAcl();
            // a folder without an ACL: the nearest ancestor folder that has one
            for (int guard = 0; a == null && oc instanceof Folder f && f.getParentFolder() != null && guard < 256; guard++) {
                oc = f.getParentFolder();
                a = oc.getAcl();
            }
        }
        if (a == null && vo.getContainers() != null) {
            Optional<Acl> first = vo.getContainers().stream()
                    .filter(c -> c.getAcl() != null)
                    .min(Comparator.comparing(Container::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                    .map(Container::getAcl);
            a = first.orElse(null);
        }
        for (Class<?> c = vo.getClass(); a == null && c != null && VersionableObject.class.isAssignableFrom(c); c = c.getSuperclass()) {
            a = find(session, Acl.TypeDefaultPrefix + c.getSimpleName());
        }
        return a != null || !systemDefaultFallback ? a : ensureSystemDefault(session);
    }

    /**
     * Give an object another ACL as part of what a lifecycle state does on entry: no CHANGE_PERMISSION check (the
     * EXECUTE_LIFECYCLE permit was checked by the caller, and changing the ACL is the point of the state). The caller
     * audits.
     */
    public static void setAclInternal(DMSSession session, VersionableObject vo, Acl acl) {
        vo.setAcl(acl);
        session.allowOwnershipChange(vo);
    }

    /** The User row of a user name, or null (the principal may be a name that has no user). */
    public static User userNamed(DMSSession session, String name) {
        if (name == null) {
            return null;
        }
        List<User> l = session.withoutAccessFilter(() -> session.createUnsecuredQuery(
                "from User u where u.name = :n order by u.id", User.class).setParameter("n", name).setMaxResults(1).list());
        return l.isEmpty() ? null : l.get(0);
    }
}
