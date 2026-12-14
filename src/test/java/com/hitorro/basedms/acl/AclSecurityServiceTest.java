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
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.ObjectLockedException;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.security.AclSecurityService;
import com.hitorro.basedms.security.CheckoutService;
import com.hitorro.basedms.security.DMSPrincipal;
import com.hitorro.basedms.security.LabelService;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Every ACL level against every operation, and the ways an entry can match a principal: the effective level is the
 * maximum over the matching entries (user, any role, owner, world); admin and system bypass; the realm stays an extra
 * condition. H2 here, PostgreSQL and MySQL in the subclasses.
 */
class AclSecurityServiceTest extends AclTestBase {
    private final AclSecurityService svc = AclSecurityService.INSTANCE;

    /** operation name -> (level it needs, the operation as the principal) */
    private enum Op {
        BROWSE(AclLevel.BROWSE), READ_CONTENT(AclLevel.READ), RELATE(AclLevel.RELATE), NEW_VERSION(AclLevel.VERSION),
        CHECK_OUT(AclLevel.VERSION), LABEL(AclLevel.VERSION), WRITE(AclLevel.WRITE), DELETE(AclLevel.DELETE);

        final AclLevel needs;

        Op(AclLevel needs) {
            this.needs = needs;
        }
    }

    /** Try the operation as the principal on a fresh object guarded by the ACL; true if it was allowed. */
    private boolean attempt(Op op, DMSPrincipal who, Acl acl) throws Exception {
        Document d = doc(op.name(), "r1", acl, "system");
        Content c = SecurityTestSupport.content(op.name() + ".txt");
        DMSSession sys = system();
        // content and a second version, so every operation has something to work on
        Document managed = (Document) sys.getObjectFromGuid(d.getGuid());
        managed.getContents().add(c);
        sys.persist(c);
        sys.commit();
        String secondVersion = null;
        if (op == Op.DELETE) {
            // a single version: deleting a whole object also needs the delete-object permit
            DMSSession sys2 = system();
            VersionableObject root = (VersionableObject) sys2.getObjectFromGuid(d.getGuid());
            VersionableObject v2 = minor(root);
            sys2.persist(v2);
            sys2.commit();
            secondVersion = v2.getGuid();
        }
        DMSSession s = as(who);
        try {
            VersionableObject o = (VersionableObject) s.getObjectFromGuid(d.getGuid());
            switch (op) {
                case BROWSE -> {
                    return o != null;
                }
                case READ_CONTENT -> {
                    return o != null && s.canReadContent(o.getContents().iterator().next());
                }
                case RELATE -> {
                    return o != null && s.hasLevel(o, AclLevel.RELATE);
                }
                case NEW_VERSION -> {
                    VersionableObject next = minor(o);
                    s.persist(next);
                    s.commit();
                    return true;
                }
                case CHECK_OUT -> {
                    CheckoutService.checkout(s, o, null);
                    s.commit();
                    return true;
                }
                case LABEL -> {
                    LabelService.assignLabel(s, o, "approved");
                    s.commit();
                    return true;
                }
                case WRITE -> {
                    o.setNote("edited");
                    s.update(o);
                    s.commit();
                    return true;
                }
                case DELETE -> {
                    VersionableObject target = (VersionableObject) s.getObjectFromGuid(secondVersion);
                    s.delete(target);
                    s.commit();
                    return true;
                }
            }
            return false;
        } catch (AccessDeniedException | NullPointerException e) {
            return false;
        } finally {
            s.rollbackAndClose();
        }
    }

    @Test
    void everyLevelAgainstEveryOperationForTheWorld() throws Exception {
        for (AclLevel level : AclLevel.values()) {
            Acl acl = acl("world-" + level, "world", level);
            for (Op op : Op.values()) {
                assertEquals(level.atLeast(op.needs), attempt(op, CAROL, acl), op + " with world " + level);
            }
        }
    }

    @Test
    void userRoleOwnerAndWorldEntriesTakeTheMaximum() {
        Acl acl = acl("mixed", "world", AclLevel.BROWSE, "role:editor", AclLevel.WRITE, "role:reader", AclLevel.READ,
                "user:bob", AclLevel.VERSION, "owner", AclLevel.DELETE);
        Document d = doc("mixed", "r1", acl, "carol");
        DMSSession s = system();
        VersionableObject o = (VersionableObject) s.getObjectFromGuid(d.getGuid());
        // alice has two roles (editor WRITE, reader READ): the higher counts
        assertEquals(AclLevel.WRITE, svc.effectiveLevel(ALICE, o));
        // bob: his own entry (VERSION) is below the editor role (WRITE)
        assertEquals(AclLevel.WRITE, svc.effectiveLevel(BOB, o));
        // carol created it: the owner entry
        assertEquals(AclLevel.DELETE, svc.effectiveLevel(CAROL, o));
        // an entry for somebody else does not apply
        Acl onlyBob = acl("onlyBob", "user:bob", AclLevel.DELETE);
        Document d2 = doc("onlyBob", "r1", onlyBob, "system");
        VersionableObject o2 = (VersionableObject) s.getObjectFromGuid(d2.getGuid());
        assertEquals(AclLevel.DELETE, svc.effectiveLevel(BOB, o2));
        assertEquals(AclLevel.NONE, svc.effectiveLevel(ALICE, o2));
        assertEquals(AclLevel.NONE, svc.effectiveLevel(CAROL, o2));
    }

    @Test
    void adminSystemAnonymousAndRealm() {
        Acl none = acl("none", "world", AclLevel.NONE);
        Document d = doc("locked", "r1", none, "system");
        VersionableObject o = (VersionableObject) system().getObjectFromGuid(d.getGuid());
        assertEquals(AclLevel.DELETE, svc.effectiveLevel(ADMIN, o), "admin bypasses");
        assertEquals(AclLevel.NONE, svc.effectiveLevel(DMSPrincipal.ANONYMOUS, o), "anonymous is denied");
        assertEquals(AclLevel.NONE, svc.effectiveLevel(CAROL, o));
        assertNotNull(as(ADMIN).getObjectFromGuid(d.getGuid()));
        assertNull(as(CAROL).getObjectFromGuid(d.getGuid()));
        assertNotNull(system().getObjectFromGuid(d.getGuid()));
        // a world grant does not cross realms
        Acl open = acl("open", "world", AclLevel.DELETE);
        Document shared = doc("shared", "r1", open, "system");
        VersionableObject so = (VersionableObject) system().getObjectFromGuid(shared.getGuid());
        assertEquals(AclLevel.DELETE, svc.effectiveLevel(CAROL, so));
        assertEquals(AclLevel.NONE, svc.effectiveLevel(OTHER_REALM, so), "realm mismatch denies even with a world grant");
        assertNull(as(OTHER_REALM).getObjectFromGuid(shared.getGuid()));
    }

    @Test
    void aLockedObjectCannotBeWrittenByAnotherUserWhateverTheAcl() {
        Acl open = acl("open2", "world", AclLevel.DELETE);
        Document d = doc("locked", "r1", open, "system");
        DMSSession a = as(ALICE);
        CheckoutService.checkout(a, (VersionableObject) a.getObjectFromGuid(d.getGuid()), "alice-laptop");
        a.commit();
        DMSSession b = as(BOB);
        VersionableObject ob = (VersionableObject) b.getObjectFromGuid(d.getGuid());
        ob.setNote("bob was here");
        assertThrows(ObjectLockedException.class, () -> b.update(ob));
    }

    @Test
    void permitsAreTheUnionOfTheMatchingEntries() {
        DMSSession s = system();
        var spec1 = new com.hitorro.basedms.security.AclService.EntrySpec(com.hitorro.base.objects.AclEntry.AccessorType.ROLE, "editor",
                AclLevel.WRITE, Set.of(com.hitorro.base.objects.ExtendedPermit.CHANGE_PERMISSION));
        var spec2 = new com.hitorro.basedms.security.AclService.EntrySpec(com.hitorro.base.objects.AclEntry.AccessorType.USER, "alice",
                AclLevel.READ, Set.of(com.hitorro.base.objects.ExtendedPermit.CHANGE_OWNER));
        Acl a = com.hitorro.basedms.security.AclService.create(s, "permits-" + java.util.UUID.randomUUID(), null, false, java.util.List.of(spec1, spec2));
        s.commit();
        Document d = doc("permits", "r1", a, "system");
        VersionableObject o = (VersionableObject) system().getObjectFromGuid(d.getGuid());
        assertTrue(svc.hasPermit(ALICE, o, com.hitorro.base.objects.ExtendedPermit.CHANGE_PERMISSION));
        assertTrue(svc.hasPermit(ALICE, o, com.hitorro.base.objects.ExtendedPermit.CHANGE_OWNER));
        assertFalse(svc.hasPermit(ALICE, o, com.hitorro.base.objects.ExtendedPermit.DELETE_OBJECT));
        assertTrue(svc.hasPermit(BOB, o, com.hitorro.base.objects.ExtendedPermit.CHANGE_PERMISSION));
        assertFalse(svc.hasPermit(BOB, o, com.hitorro.base.objects.ExtendedPermit.CHANGE_OWNER));
        assertTrue(svc.hasPermit(ADMIN, o, com.hitorro.base.objects.ExtendedPermit.DELETE_OBJECT));
    }
}
