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
package com.hitorro.basedms.acl;

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.ExtendedPermit;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The stored values of the levels and permits are part of the schema: this test is the contract. */
class AclLevelTest {
    @Test
    void levelsAreOrderedAndTheirStoredValuesAreFixed() {
        AclLevel[] expected = {AclLevel.NONE, AclLevel.BROWSE, AclLevel.READ, AclLevel.RELATE, AclLevel.VERSION,
                AclLevel.WRITE, AclLevel.DELETE};
        assertArrayEquals(expected, AclLevel.values());
        for (int i = 0; i < expected.length; i++) {
            assertEquals(i, expected[i].value(), expected[i].name());
            assertSame(expected[i], AclLevel.of(i));
        }
        assertEquals(0, AclLevel.NONE.value());
        assertEquals(1, AclLevel.BROWSE.value());
        assertEquals(2, AclLevel.READ.value());
        assertEquals(3, AclLevel.RELATE.value());
        assertEquals(4, AclLevel.VERSION.value());
        assertEquals(5, AclLevel.WRITE.value());
        assertEquals(6, AclLevel.DELETE.value());
    }

    @Test
    void aHigherLevelIncludesTheLowerOnes() {
        for (AclLevel a : AclLevel.values()) {
            for (AclLevel b : AclLevel.values()) {
                assertEquals(a.ordinal() >= b.ordinal(), a.atLeast(b), a + " vs " + b);
                assertSame(a.ordinal() >= b.ordinal() ? a : b, AclLevel.max(a, b));
            }
        }
    }

    @Test
    void unknownStoredValuesFailSafe() {
        assertSame(AclLevel.NONE, AclLevel.of(-3));
        assertSame(AclLevel.DELETE, AclLevel.of(99));
    }

    @Test
    void permitBitsAreFixedAndRoundTripThroughTheMask() {
        assertEquals(1, ExtendedPermit.CHANGE_PERMISSION.bit());
        assertEquals(2, ExtendedPermit.CHANGE_OWNER.bit());
        assertEquals(4, ExtendedPermit.CHANGE_LOCATION.bit());
        assertEquals(8, ExtendedPermit.EXECUTE_LIFECYCLE.bit());
        assertEquals(16, ExtendedPermit.DELETE_OBJECT.bit());
        assertEquals(5, ExtendedPermit.values().length);
        assertEquals(31, ExtendedPermit.toMask(EnumSet.allOf(ExtendedPermit.class)));
        assertEquals(0, ExtendedPermit.toMask(null));
        for (int mask = 0; mask < 32; mask++) {
            Set<ExtendedPermit> s = ExtendedPermit.fromMask(mask);
            assertEquals(mask, ExtendedPermit.toMask(s));
        }
    }
}
