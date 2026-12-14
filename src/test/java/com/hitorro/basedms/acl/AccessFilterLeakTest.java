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

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** HITORRO-80 item 2: existence and counts of hidden objects do not leak through any query shape. */
class AccessFilterLeakTest extends AclTestBase {
    private String hidden;
    private String shown;

    @BeforeAll
    void data() {
        Acl none = acl("leak-hidden", "user:alice", AclLevel.WRITE);
        Acl open = acl("leak-open", "world", AclLevel.READ);
        hidden = doc("secret-title", "r1", none, "system").getGuid();
        shown = doc("public-title", "r1", open, "system").getGuid();
    }

    private DMSSession carol() {
        return as(CAROL);
    }

    @Test
    void countsAndPlainListsExcludeHiddenObjects() {
        DMSSession s = carol();
        assertEquals(1L, s.createQuery("select count(d) from Document d where d.guid in (:a, :b)", Long.class)
                .setParameter("a", hidden).setParameter("b", shown).uniqueResult());
        assertEquals(List.of(shown), s.createQuery("select d.guid from Document d where d.guid in (:a, :b)", String.class)
                .setParameter("a", hidden).setParameter("b", shown).list());
    }

    @Test
    void subqueriesExistsAndInDoNotSeeHiddenRows() {
        DMSSession s = carol();
        assertEquals(0L, s.createQuery("select count(d) from Document d where d.guid = :s and exists (select 1 from Document h where h.guid = :h)", Long.class)
                .setParameter("s", shown).setParameter("h", hidden).uniqueResult());
        assertEquals(0L, s.createQuery("select count(d) from Document d where d.guid = :s and d.guid in (select h.guid from Document h where h.guid = :h)", Long.class)
                .setParameter("s", shown).setParameter("h", hidden).uniqueResult());
        assertEquals(0L, s.createQuery("select count(d) from Document d where d.guid = :s and (select count(h) from Document h where h.guid = :h) > 0", Long.class)
                .setParameter("s", shown).setParameter("h", hidden).uniqueResult());
    }

    @Test
    void joinsAndSecondRootsDoNotSeeHiddenRows() {
        DMSSession s = carol();
        assertEquals(0L, s.createQuery("select count(a) from Document a, Document h where a.guid = :s and h.guid = :h", Long.class)
                .setParameter("s", shown).setParameter("h", hidden).uniqueResult());
        assertEquals(0L, s.createQuery("select count(a) from Document a join VersionableObject h on h.guid = :h where a.guid = :s", Long.class)
                .setParameter("s", shown).setParameter("h", hidden).uniqueResult());
        assertEquals(0L, s.createQuery("select count(a) from VersionableObject a where a.guid = :h", Long.class)
                .setParameter("h", hidden).uniqueResult(), "the supertype sees no more than the subtype");
    }

    @Test
    void anAuthorisedUserSeesBothAndSoDoesTheAdmin() {
        for (var p : new com.hitorro.basedms.security.DMSPrincipal[]{ALICE, ADMIN}) {
            assertEquals(2L, as(p).createQuery("select count(d) from Document d where d.guid in (:a, :b)", Long.class)
                    .setParameter("a", hidden).setParameter("b", shown).uniqueResult(), p.userName());
        }
    }

    @Test
    void realmIsAnAdditionalConditionOnTopOfTheAcl() {
        assertEquals(0L, as(OTHER_REALM).createQuery("select count(d) from Document d where d.guid = :s", Long.class)
                .setParameter("s", shown).uniqueResult());
    }
}
