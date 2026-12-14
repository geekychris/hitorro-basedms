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
import com.hitorro.base.objects.AclEntry;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.ExtendedPermit;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.User;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.security.AclService;
import com.hitorro.basedms.security.DMSPrincipal;
import com.hitorro.basedms.session.DMSRealmSecurityModel;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DbMatrixTest;
import com.hitorro.basedms.session.SystemSessions;
import org.junit.jupiter.api.AfterEach;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Shared helpers of the phase 2 tests: sessions that are closed after each test, principals, ACLs and documents.
 * H2 here; the PostgreSQL and MySQL subclasses of each test only supply the database.
 */
public abstract class AclTestBase extends DbMatrixTest {
    public static final DMSPrincipal ALICE = new DMSPrincipal("alice", "alice", Set.of("editor", "reader"), "r1");
    public static final DMSPrincipal BOB = new DMSPrincipal("bob", "bob", Set.of("editor"), "r1");
    public static final DMSPrincipal CAROL = new DMSPrincipal("carol", "carol", Set.of(), "r1");
    public static final DMSPrincipal OTHER_REALM = new DMSPrincipal("dave", "dave", Set.of("editor"), "r2");
    public static final DMSPrincipal ADMIN = new DMSPrincipal("root", "root", Set.of("admin"), "r9");

    private final List<DMSSession> opened = new ArrayList<>();

    @AfterEach
    void closeSessions() {
        for (DMSSession s : opened) {
            try {
                s.rollbackAndClose();
            } catch (RuntimeException ignored) {
                // best effort: the test pool is small
            }
        }
        opened.clear();
    }

    /** Close the sessions opened so far (a test that switches principals many times). */
    protected void closeAll() {
        closeSessions();
    }

    protected DMSSession as(DMSPrincipal p) {
        DMSSession s = newSession();
        opened.add(s);
        s.setSecurityModel(DMSRealmSecurityModel.me);
        s.setPrincipal(p);
        return s;
    }

    protected DMSSession securityOff() {
        DMSSession s = newSession();
        opened.add(s);
        return s;
    }

    protected DMSSession system() {
        DMSSession s = SystemSessions.open();
        opened.add(s);
        return s;
    }

    /** A user row (private to itself and administrators) and its password. */
    protected User user(String name, String realm) {
        DMSSession s = system();
        User u = new User();
        SecurityTestSupport.initRoot(u);
        u.setName(name);
        u.setRealm(realm);
        s.persist(u);
        s.commit();
        // the system session persists with the system realm: put the realm under test
        return u;
    }

    /** Create an ACL with the given entries (a user entry is "user:alice", a role entry "role:editor", "owner", "world"). */
    protected Acl acl(String name, Object... entries) {
        DMSSession s = system();
        List<AclService.EntrySpec> specs = new ArrayList<>();
        for (int i = 0; i < entries.length; i += 2) {
            String who = (String) entries[i];
            AclLevel level = (AclLevel) entries[i + 1];
            String[] p = who.split(":", 2);
            specs.add(new AclService.EntrySpec(AclEntry.AccessorType.of(p[0]), p.length > 1 ? p[1] : null, level,
                    EnumSet.noneOf(ExtendedPermit.class)));
        }
        Acl a = AclService.create(s, name + "-" + UUID.randomUUID(), null, false, specs);
        s.commit();
        return a;
    }

    /** A document in a realm with an ACL and an owner (by name), created by the system. */
    protected Document doc(String title, String realm, Acl acl, String creator) {
        DMSSession s = system();
        Document d = SecurityTestSupport.document(title);
        d.setAcl(acl == null ? null : s.createUnsecuredQuery("from Acl a where a.id = :i", Acl.class).setParameter("i", acl.getId()).uniqueResult());
        s.persist(d);
        s.commit();
        DMSSession u = system();
        u.createUnsecuredQuery("update VersionableObject v set v.realm = :r, v.creator = :c where v.id = :id")
                .setParameter("r", realm).setParameter("c", creator).setParameter("id", d.getId()).executeUpdate();
        u.commit();
        return d;
    }

    /** A new minor version, with a guid (the BeforePersist trigger that makes one is not running in tests). */
    protected static VersionableObject minor(VersionableObject o) throws Exception {
        VersionableObject v = o.createMinorVersion();
        v.setGuid(SecurityTestSupport.typeCode(v.getClass()) + ":" + UUID.randomUUID());
        return v;
    }

    protected static VersionableObject major(VersionableObject o) throws Exception {
        VersionableObject v = o.createMajorVersion();
        v.setGuid(SecurityTestSupport.typeCode(v.getClass()) + ":" + UUID.randomUUID());
        return v;
    }

    protected static VersionableObject branch(VersionableObject o) throws Exception {
        VersionableObject v = o.createBranchVersion();
        v.setGuid(SecurityTestSupport.typeCode(v.getClass()) + ":" + UUID.randomUUID());
        return v;
    }

    // ---- version trees, built the way an application does: one session per step, source loaded by guid

    /** A new root document (system, security model off) committed; its guid. */
    protected String newRoot(String title) {
        DMSSession s = system();
        Document d = SecurityTestSupport.document(title);
        s.persist(d);
        s.commit();
        return d.getGuid();
    }

    protected String newMinor(String sourceGuid) throws Exception {
        return newVersionOf(sourceGuid, 'n');
    }

    protected String newMajor(String sourceGuid) throws Exception {
        return newVersionOf(sourceGuid, 'j');
    }

    protected String newBranch(String sourceGuid) throws Exception {
        return newVersionOf(sourceGuid, 'b');
    }

    protected String newBranchTakingCurrent(String sourceGuid) throws Exception {
        return newVersionOf(sourceGuid, 'c');
    }

    private String newVersionOf(String guid, char kind) throws Exception {
        DMSSession s = system();
        VersionableObject src = (VersionableObject) s.getObjectFromGuid(guid);
        VersionableObject v = switch (kind) {
            case 'n' -> src.createMinorVersion();
            case 'j' -> src.createMajorVersion();
            case 'c' -> src.createBranchVersion(s, true);
            default -> src.createBranchVersion(s, false);
        };
        v.setGuid(SecurityTestSupport.typeCode(v.getClass()) + ":" + UUID.randomUUID());
        s.persist(v);
        s.commit();
        return v.getGuid();
    }

    protected VersionableObject load(String guid) {
        return (VersionableObject) system().getObjectFromGuid(guid);
    }

    protected String labelOf(String guid) {
        return load(guid).getVersionLabel();
    }

    /** The guid of the version that has the label (CURRENT, LATEST, or a symbolic one), as the system sees it. */
    protected String labelled(String rootGuid, String label) {
        VersionableObject v = com.hitorro.basedms.security.LabelService.findByLabel(system(), rootGuid, label);
        return v == null ? null : v.getGuid();
    }

    protected static VersionableObject reload(DMSSession s, VersionableObject v) {
        return (VersionableObject) s.getObjectFromGuid(v.getGuid());
    }
}
