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

import com.hitorro.basedms.BranchLabels;
import com.hitorro.util.versioning.VersioningUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BranchLabelsTest {
    @Test
    void theFirstBranchAgreesWithVersioningUtil() {
        for (String l : new String[]{"1.0", "1.1", "2.0", "3.7", "10.12"}) {
            assertEquals(VersioningUtil.getBranch(l), BranchLabels.next(l, List.of()), l);
        }
    }

    @Test
    void branchesAreNumberedPerParentAndNumbersAreNotReused() {
        assertEquals("1.0.1.0", BranchLabels.next("1.0", List.of()));
        assertEquals("1.0.2.0", BranchLabels.next("1.0", List.of("1.0.1.0")));
        assertEquals("1.0.3.0", BranchLabels.next("1.0", List.of("1.0.1.0", "1.0.2.0")));
        // branch 1 was deleted: the number 2 is still the highest, so the next is 3
        assertEquals("1.0.3.0", BranchLabels.next("1.0", List.of("1.0.2.0")));
        // versions on a branch count for their branch
        assertEquals("1.0.3.0", BranchLabels.next("1.0", List.of("1.0.1.0", "1.0.1.1", "1.0.2.4")));
        // other parents and malformed labels are ignored
        assertEquals("1.1.1.0", BranchLabels.next("1.1", List.of("1.0.5.0", "1.10.5.0", "x.y", "")));
        assertEquals("1.0.1.0", BranchLabels.next("1.0", java.util.Arrays.asList("1.0.x.0", null)));
        // a branch of a branch
        assertEquals("1.0.1.1.1.0", BranchLabels.next("1.0.1.1", List.of()));
    }

    @Test
    void labelsOnABranchCountUpOnTheLastSegment() {
        assertEquals("1.0.1.1", BranchLabels.nextOnBranch("1.0.1.0"));
        assertEquals("1.0.2.10", BranchLabels.nextOnBranch("1.0.2.9"));
        assertTrue(BranchLabels.isBranchLabel("1.0.1.0"));
        assertFalse(BranchLabels.isBranchLabel("1.0"));
        assertFalse(BranchLabels.isBranchLabel(null));
    }
}
