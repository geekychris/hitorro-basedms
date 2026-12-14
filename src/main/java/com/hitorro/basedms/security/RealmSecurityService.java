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
import java.util.Objects;

/**
 * The phase 1 realm semantics, kept as the reference for what an object without an ACL grants ({@link AclSecurityService}
 * applies them to such legacy objects). Not used by {@code DMSRealmSecurityModel} any more. Same rule as before: an object is visible when it has no realm, when its realm is the principal's
 * realm, or when the principal is an admin. An anonymous principal sees nothing. Write and delete use the same rule
 * in this phase. Objects that are not versionable (they have no realm) are not restricted here; {@link Content} is
 * judged by its owner.
 */
@Deprecated
public final class RealmSecurityService implements SecurityService {
    public static final RealmSecurityService INSTANCE = new RealmSecurityService();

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
}
