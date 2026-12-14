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
package com.hitorro.basedms.session;


import com.hitorro.basedms.security.OpenSecurityService;
import com.hitorro.basedms.security.RealmSecurityService;
import com.hitorro.basedms.security.SecurityService;

public abstract class DMSSecurityModel {
    /**
     * The switch: when false (the default) no access checks run anywhere, so existing apps behave as before.
     */
    public boolean isEnabled() {
        return false;
    }

    /**
     * The service every read and write path asks. A model that is enabled gets the realm rules unless it supplies
     * its own; a disabled one gets the open service.
     */
    public SecurityService getSecurityService() {
        return isEnabled() ? RealmSecurityService.INSTANCE : OpenSecurityService.INSTANCE;
    }
}
