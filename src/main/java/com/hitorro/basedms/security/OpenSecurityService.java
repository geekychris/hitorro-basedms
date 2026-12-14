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

/**
 * Allows everything. Used when a session's security model is disabled, so apps that never turn security on behave as
 * before.
 */
public final class OpenSecurityService implements SecurityService {
    public static final OpenSecurityService INSTANCE = new OpenSecurityService();

    private OpenSecurityService() {
    }

    public boolean canRead(DMSPrincipal principal, Object object) {
        return true;
    }

    public boolean canWrite(DMSPrincipal principal, Object object) {
        return true;
    }

    public boolean canDelete(DMSPrincipal principal, Object object) {
        return true;
    }

    public boolean canRead(DMSPrincipal principal, Content content, VersionableObject owner) {
        return true;
    }

    @Override
    public AclLevel effectiveLevel(DMSPrincipal principal, Object object) {
        return AclLevel.DELETE;
    }

    @Override
    public boolean hasPermit(DMSPrincipal principal, Object object, ExtendedPermit permit) {
        return true;
    }
}
