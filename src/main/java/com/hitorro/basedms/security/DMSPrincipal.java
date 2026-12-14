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

import com.hitorro.base.objects.Permission;
import com.hitorro.base.objects.Role;
import com.hitorro.base.objects.User;

import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Who a {@link com.hitorro.basedms.session.DMSSession} acts for: the subject (a stable id, the user name or an OIDC
 * subject), the user name, role names (lower case) and the effective realm. A principal with no user name and no
 * subject is anonymous.
 *
 * @param subject  stable identifier of the caller; may equal userName
 * @param userName the {@code User.name}, null for anonymous
 * @param roles    role names, lower case
 * @param realm    the realm the caller works in; null means only objects without a realm
 */
public record DMSPrincipal(String subject, String userName, Set<String> roles, String realm) {
    public static final String AdminRole = "admin";
    public static final DMSPrincipal ANONYMOUS = new DMSPrincipal(null, null, Set.of(), null);
    /**
     * The principal of internal, system work (schema migrations, raw JDBC, token lookups). It acts as an administrator
     * and is recognised by identity ({@link #isSystem()}), never by value: a record with the same fields is just an
     * ordinary principal. Only {@code DMSSessionFactory.getSystemSession()} hands it to a session; {@code
     * DMSSession.setPrincipal} refuses it.
     */
    public static final DMSPrincipal SYSTEM = new DMSPrincipal("system", "system", Set.of(AdminRole), null);

    public DMSPrincipal {
        Set<String> lower = new HashSet<>();
        if (roles != null) {
            for (String r : roles) {
                if (r != null) {
                    lower.add(r.toLowerCase(Locale.ROOT));
                }
            }
        }
        roles = Collections.unmodifiableSet(lower);
        if (realm != null && realm.isEmpty()) {
            realm = null;
        }
    }

    /**
     * True only for the {@link #SYSTEM} instance itself (identity, not equality, so a forged principal does not
     * qualify).
     */
    public boolean isSystem() {
        return this == SYSTEM;
    }

    public boolean isAnonymous() {
        return userName == null && subject == null;
    }

    /**
     * True for the administrator role. Same matching as {@code User.hasRole}: case-insensitive.
     */
    public boolean isAdmin() {
        return roles.contains(AdminRole);
    }

    public boolean hasRole(String role) {
        return role != null && roles.contains(role.toLowerCase(Locale.ROOT));
    }

    /**
     * Build the principal for a user. Must run while the user's roles can still be loaded (inside the session). A
     * permission called "admin" counts as the admin role.
     */
    public static DMSPrincipal of(User user) {
        if (user == null) {
            return ANONYMOUS;
        }
        Set<String> roleNames = new HashSet<>();
        if (user.getRoles() != null) {
            for (Role r : user.getRoles()) {
                roleNames.add(r.getName());
                if (r.getPermissions() != null) {
                    for (Permission p : r.getPermissions()) {
                        if (p.getName() != null && AdminRole.equalsIgnoreCase(p.getName())) {
                            roleNames.add(AdminRole);
                        }
                    }
                }
            }
        }
        String subject = user.getOidcSubject() != null ? user.getOidcSubject() : user.getName();
        return new DMSPrincipal(subject, user.getName(), roleNames, user.getRealm());
    }
}
