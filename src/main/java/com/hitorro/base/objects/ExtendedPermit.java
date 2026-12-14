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
package com.hitorro.base.objects;

import java.util.Collection;
import java.util.EnumSet;
import java.util.Set;

/**
 * Permits an {@link AclEntry} can carry on top of its level. Stored as a bit mask; the bit values are part of the
 * schema and must not change.
 */
public enum ExtendedPermit {
    CHANGE_PERMISSION(1), CHANGE_OWNER(2), CHANGE_LOCATION(4), EXECUTE_LIFECYCLE(8), DELETE_OBJECT(16);

    private final int bit;

    ExtendedPermit(int bit) {
        this.bit = bit;
    }

    public int bit() {
        return bit;
    }

    public static int toMask(Collection<ExtendedPermit> permits) {
        int m = 0;
        if (permits != null) {
            for (ExtendedPermit p : permits) {
                m |= p.bit;
            }
        }
        return m;
    }

    public static Set<ExtendedPermit> fromMask(int mask) {
        Set<ExtendedPermit> s = EnumSet.noneOf(ExtendedPermit.class);
        for (ExtendedPermit p : values()) {
            if ((mask & p.bit) != 0) {
                s.add(p);
            }
        }
        return s;
    }
}
