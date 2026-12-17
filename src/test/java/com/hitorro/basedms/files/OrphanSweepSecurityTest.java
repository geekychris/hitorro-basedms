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
package com.hitorro.basedms.files;

import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.security.DMSPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** HITORRO-106: the sweep is for administrators only. */
class OrphanSweepSecurityTest extends FileTestBase {
    @BeforeEach
    void setUp() throws Exception {
        useStore("sweepsec");
    }

    @Test
    void anonymousAndNonAdminAreRefused() throws Exception {
        Path o = file(store, "00/o.bin", "x");
        // an anonymous principal that carries the admin role (HITORRO-102's re-index hole) is refused too
        DMSPrincipal anonAdmin = new DMSPrincipal(null, null, java.util.Set.of(DMSPrincipal.AdminRole), null);
        assertTrue(anonAdmin.isAnonymous() && anonAdmin.isAdmin());
        for (DMSPrincipal p : new DMSPrincipal[]{DMSPrincipal.ANONYMOUS, anonAdmin, ALICE, CAROL}) {
            assertThrows(AccessDeniedException.class, () -> OrphanSweep.run(as(p), false), "dry " + p);
            assertThrows(AccessDeniedException.class, () -> OrphanSweep.run(as(p), true), "real " + p);
        }
        assertTrue(Files.exists(o), "nothing was touched");
    }

    @Test
    void adminSucceeds() throws Exception {
        file(store, "00/ref.bin", "r");
        content(store, "00/ref.bin");
        Path o = file(store, "00/o.bin", "x");
        SweepReport r = OrphanSweep.run(as(ADMIN), true);
        assertEquals(1, r.deletedCount());
        assertFalse(Files.exists(o));
    }
}
