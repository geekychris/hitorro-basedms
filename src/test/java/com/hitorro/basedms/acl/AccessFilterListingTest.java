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
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.security.DMSPrincipal;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The SQL filter and the Java evaluation (canRead) must agree on every object, for every principal: a generated matrix
 * of 1,000 objects over ACLs, realms, owners and legacy rows.
 */
class AccessFilterListingTest extends AclTestBase {
    private static final int N = 1000;
    private final List<String> guids = new ArrayList<>();

    @BeforeAll
    void matrix() {
        Acl[] acls = {
                null,   // legacy row: the phase 1 realm rule
                acl("m-world-read", "world", AclLevel.READ),
                acl("m-world-browse", "world", AclLevel.BROWSE),
                acl("m-none", "world", AclLevel.NONE),
                acl("m-alice", "user:alice", AclLevel.WRITE),
                acl("m-editor", "role:editor", AclLevel.READ),
                acl("m-owner", "owner", AclLevel.DELETE),
                acl("m-mixed", "world", AclLevel.NONE, "role:reader", AclLevel.READ, "user:bob", AclLevel.BROWSE),
        };
        String[] realms = {"r1", "r2", null};
        String[] owners = {"alice", "bob", "carol", "system"};
        DMSSession s = system();
        List<Document> docs = new ArrayList<>();
        for (int i = 0; i < N; i++) {
            Document d = SecurityTestSupport.document("matrix-" + i);
            Acl a = acls[i % acls.length];
            if (a != null) {
                d.setAcl(s.createUnsecuredQuery("from Acl a where a.id = :i", Acl.class).setParameter("i", a.getId()).uniqueResult());
            }
            s.persist(d);
            docs.add(d);
        }
        s.commit();
        DMSSession u = system();
        for (int i = 0; i < N; i++) {
            u.createUnsecuredQuery("update VersionableObject v set v.realm = :r, v.creator = :c where v.id = :id")
                    .setParameter("r", realms[(i / 3) % realms.length]).setParameter("c", owners[(i / 7) % owners.length])
                    .setParameter("id", docs.get(i).getId()).executeUpdate();
            guids.add(docs.get(i).getGuid());
        }
        u.commit();
    }

    private Set<String> listed(DMSPrincipal p) {
        return new HashSet<>(as(p).createQuery("select d.guid from Document d where d.title like 'matrix-%'", String.class).list());
    }

    private Set<String> evaluated(DMSPrincipal p) {
        DMSSession s = as(p);
        DMSSession sys = system();
        Set<String> out = new HashSet<>();
        for (String g : guids) {
            Object o = sys.getObjectFromGuid(g);
            // evaluate on an object loaded by the system, as the principal
            if (s.canRead(o)) {
                out.add(g);
            }
        }
        return out;
    }

    @Test
    void theListingAgreesWithTheJavaEvaluationForEveryPrincipal() {
        DMSPrincipal anonymous = new DMSPrincipal(null, null, Set.of(), null);
        for (DMSPrincipal p : new DMSPrincipal[]{ALICE, BOB, CAROL, OTHER_REALM, ADMIN, anonymous}) {
            Set<String> sql = listed(p);
            Set<String> java = evaluated(p);
            Set<String> onlySql = new HashSet<>(sql);
            onlySql.removeAll(java);
            Set<String> onlyJava = new HashSet<>(java);
            onlyJava.removeAll(sql);
            assertTrue(onlySql.isEmpty() && onlyJava.isEmpty(),
                    p.userName() + ": only in SQL " + onlySql.size() + ", only in Java " + onlyJava.size());
            assertFalse(sql.isEmpty() && p != anonymous && p != OTHER_REALM && p != CAROL, p.userName() + " sees something");
        }
        assertEquals(N, listed(ADMIN).size() + 0 * guids.size(), "an administrator sees every object");
        assertTrue(listed(CAROL).size() < N, "and others see less");
    }
}
