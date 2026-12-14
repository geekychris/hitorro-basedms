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
import com.hitorro.base.objects.ApiToken;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.ExtendedPermit;
import com.hitorro.base.objects.User;
import com.hitorro.base.objects.VersionableObject;
import org.hibernate.proxy.HibernateProxy;

import java.util.Objects;

/**
 * Decides by per-object access control lists. The effective level of a principal on an object is the maximum over the
 * entries of the object's {@link Acl} that match it: an entry for the user name, for any of the user's roles, an
 * {@code owner} entry when the principal owns the object, and {@code world} entries. Extended permits are the union of
 * the matching entries' permits. Administrators and the system have everything. The realm check stays as an extra
 * condition: a principal never reaches an object of another realm, whatever the ACL grants.
 *
 * <p>Objects with no ACL (everything stored before 4.3.0) keep the phase 1 rule: the same realm (or no realm) grants
 * read, write and delete. A {@link User} row is only visible to itself, administrators and the system.
 *
 * <p>The same rule is written in SQL as the {@link AccessFilter}, which is what queries see; this is the form for
 * objects that are loaded by id. {@code AccessFilterAgreementTest} keeps them in step.
 */
public final class AclSecurityService implements SecurityService {
    public static final AclSecurityService INSTANCE = new AclSecurityService();

    /** Level and extended permits together. */
    public record Grant(AclLevel level, int permits) {
        static final Grant NONE = new Grant(AclLevel.NONE, 0);
    }

    private AclSecurityService() {
    }

    private static Object unwrap(Object o) {
        if (o instanceof HibernateProxy hp) {
            return hp.getHibernateLazyInitializer().getImplementation();
        }
        return o;
    }

    private static boolean usable(DMSPrincipal p) {
        return p != null && !p.isAnonymous();
    }

    /** What the principal may do with an object. */
    public Grant grant(DMSPrincipal principal, Object object) {
        if (!usable(principal)) {
            return Grant.NONE;
        }
        Object o = unwrap(object);
        if (principal.isAdmin()) {
            return new Grant(AclLevel.DELETE, allPermits());
        }
        if (o instanceof VersionableObject vo) {
            return grantOnVersionable(principal, vo);
        }
        if (o instanceof Content) {
            return Grant.NONE;   // judged by its owner: canRead(principal, content, owner)
        }
        if (o instanceof ApiToken) {
            return Grant.NONE;   // tokens are administrator-only through a plain query
        }
        return new Grant(AclLevel.DELETE, allPermits());   // not versionable: no ACL, as in phase 1
    }

    private static int allPermits() {
        return ExtendedPermit.toMask(java.util.EnumSet.allOf(ExtendedPermit.class));
    }

    private Grant grantOnVersionable(DMSPrincipal principal, VersionableObject vo) {
        if (vo.getRealm() != null && !Objects.equals(vo.getRealm(), principal.realm())) {
            return Grant.NONE;
        }
        if (vo instanceof User u && !Objects.equals(u.getName(), principal.userName())) {
            return Grant.NONE;   // users are private to themselves, administrators and the system
        }
        Acl acl = vo.getAcl();
        if (acl == null) {
            // legacy object: the phase 1 realm rule granted read, write and delete
            return new Grant(AclLevel.DELETE, ExtendedPermit.DELETE_OBJECT.bit());
        }
        AclLevel best = AclLevel.NONE;
        int permits = 0;
        Boolean owns = null;
        for (AclEntry e : acl.getEntries()) {
            boolean match = switch (e.getAccessorType()) {
                case WORLD -> true;
                case USER -> e.getAccessorName().equals(principal.userName());
                case ROLE -> principal.hasRole(e.getAccessorName());
                case OWNER -> {
                    if (owns == null) {
                        owns = owns(principal, vo);
                    }
                    yield owns;
                }
            };
            if (match) {
                best = AclLevel.max(best, e.getLevel());
                permits |= e.getExtendedPermitsMask();
            }
        }
        return new Grant(best, permits);
    }

    /** The owner is the {@code owner} user; an object without one belongs to its creator. */
    static boolean owns(DMSPrincipal principal, VersionableObject vo) {
        User owner = vo.getOwner();
        if (owner != null) {
            return Objects.equals(owner.getName(), principal.userName());
        }
        return vo.getCreator() != null && vo.getCreator().equals(principal.userName());
    }

    @Override
    public AclLevel effectiveLevel(DMSPrincipal principal, Object object) {
        return grant(principal, object).level();
    }

    @Override
    public boolean hasPermit(DMSPrincipal principal, Object object, ExtendedPermit permit) {
        return (grant(principal, object).permits() & permit.bit()) != 0;
    }

    public boolean canRead(DMSPrincipal principal, Object object) {
        Object o = unwrap(object);
        if (o instanceof Content || o instanceof ApiToken) {
            return usable(principal) && principal.isAdmin();
        }
        return effectiveLevel(principal, o).atLeast(AclLevel.BROWSE);
    }

    public boolean canWrite(DMSPrincipal principal, Object object) {
        return effectiveLevel(principal, object).atLeast(AclLevel.WRITE);
    }

    public boolean canDelete(DMSPrincipal principal, Object object) {
        return effectiveLevel(principal, object).atLeast(AclLevel.DELETE);
    }

    public boolean canRead(DMSPrincipal principal, Content content, VersionableObject owner) {
        if (!usable(principal)) {
            return false;
        }
        if (principal.isAdmin()) {
            return true;
        }
        return owner != null && effectiveLevel(principal, owner).atLeast(AclLevel.READ);
    }
}
