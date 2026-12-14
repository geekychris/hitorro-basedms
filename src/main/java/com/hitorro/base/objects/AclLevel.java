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

/**
 * The access levels of an {@link Acl} entry, ordered: a higher level includes every lower one. The stored int values
 * are part of the schema and must not change (see AclLevelTest).
 * <ul>
 *   <li>NONE: no access, the object does not exist for the principal;</li>
 *   <li>BROWSE: see the metadata (and find the object in listings);</li>
 *   <li>READ: read the content;</li>
 *   <li>RELATE: annotate, reference and contain;</li>
 *   <li>VERSION: create new versions, check out, assign labels;</li>
 *   <li>WRITE: edit this version;</li>
 *   <li>DELETE: delete it.</li>
 * </ul>
 */
public enum AclLevel {
    NONE(0), BROWSE(1), READ(2), RELATE(3), VERSION(4), WRITE(5), DELETE(6);

    private final int value;

    AclLevel(int value) {
        this.value = value;
    }

    /** The stored value. */
    public int value() {
        return value;
    }

    public boolean atLeast(AclLevel other) {
        return value >= other.value;
    }

    public static AclLevel of(int value) {
        for (AclLevel l : values()) {
            if (l.value == value) {
                return l;
            }
        }
        return value <= 0 ? NONE : DELETE;
    }

    public static AclLevel max(AclLevel a, AclLevel b) {
        return a.value >= b.value ? a : b;
    }
}
