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

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** CURRENT is maintained by the system: set on create, moved by new versions that continue the line, not by branches. */
class CurrentPointerTest extends AclTestBase {

    @Test
    void currentIsSetOnCreateAndMovesWithMajorAndMinorVersions() throws Exception {
        String v1 = newRoot("current");
        assertEquals(v1, labelled(v1, "CURRENT"));
        String v2 = newMinor(v1);
        assertEquals(v2, labelled(v1, "CURRENT"));
        String v3 = newMajor(v2);
        assertEquals(v3, labelled(v1, "CURRENT"));
        assertEquals(v3, labelled(v1, "LATEST"));
    }

    @Test
    void aBranchDoesNotTakeCurrentUnlessAsked() throws Exception {
        String v1 = newRoot("branches");
        String v2 = newMinor(v1);
        String b = newBranch(v1);
        assertEquals(v2, labelled(v1, "CURRENT"), "a branch version does not take CURRENT");
        String b2 = newMinor(b);
        assertEquals(v2, labelled(v1, "CURRENT"), "nor does a version that continues a branch");
        assertEquals(v2, labelled(v1, "LATEST"), "LATEST is the head of the main line");
        String c = newBranchTakingCurrent(v2);
        assertEquals(c, labelled(v1, "CURRENT"));
        assertNotEquals(b2, c);
    }

    @Test
    void aVersionContinuingAnOlderCurrentDoesNotStealIt() throws Exception {
        String v1 = newRoot("older");
        String v2 = newMinor(v1);
        // CURRENT is put back on v1 (by the system: users cannot move CURRENT)
        com.hitorro.basedms.session.DMSSession s = system();
        com.hitorro.basedms.security.LabelService.setCurrentInternal(s, (com.hitorro.base.objects.VersionableObject) s.getObjectFromGuid(v1));
        s.commit();
        assertEquals(v1, labelled(v1, "CURRENT"), "assigning CURRENT to an older version moves it");
        String v3 = newMinor(v2);
        assertEquals(v1, labelled(v1, "CURRENT"), "a new head does not move a CURRENT that was put elsewhere");
        assertEquals(v3, labelled(v1, "LATEST"));
    }
}
