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
import com.hitorro.base.objects.Container;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.security.AclService;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Where a new object's ACL comes from: its owning container, else the lowest-id container that has one, else the
 * type default {@code default.<Type>}, else {@code sys.default}. The ACL is shared by reference at creation.
 */
class AclInheritanceTest extends AclTestBase {

    private String container(Acl acl) {
        DMSSession s = system();
        Container c = new Container();
        SecurityTestSupport.initRoot(c);
        c.setQueryString("from Document");
        if (acl != null) {
            c.setAcl(AclServiceHelper.reload(s, acl));
        }
        s.persist(c);
        s.commit();
        return c.getGuid();
    }

    private Acl aclOf(String guid) {
        return load(guid).getAcl();
    }

    private Document newDocument(DMSSession s, Container owning, Container... others) {
        Document d = SecurityTestSupport.document("inherit-" + UUID.randomUUID());
        if (owning != null) {
            d.setOwningContainer(owning);
        }
        for (Container c : others) {
            d.addContainer(c);
        }
        s.persist(d);
        s.commit();
        return d;
    }

    @Test
    void aNewObjectTakesTheAclOfItsOwningContainer() {
        Acl a = acl("inh-a", "world", AclLevel.READ);
        String folder = container(a);
        DMSSession s = as(ALICE);
        Document d = newDocument(s, (Container) s.getObjectFromGuid(folder));
        assertEquals(a.getId(), aclOf(d.getGuid()).getId());
    }

    @Test
    void withSeveralContainersTheLowestIdOneThatHasAnAclWins() {
        Acl first = acl("inh-first", "world", AclLevel.READ);
        Acl second = acl("inh-second", "world", AclLevel.WRITE);
        String noAcl = container(null);
        String c1 = container(first);
        String c2 = container(second);
        DMSSession s = as(ALICE);
        Document d = newDocument(s, null, (Container) s.getObjectFromGuid(c2), (Container) s.getObjectFromGuid(noAcl),
                (Container) s.getObjectFromGuid(c1));
        assertEquals(first.getId(), aclOf(d.getGuid()).getId(), "c1 was created before c2, and the container without an ACL is skipped");
    }

    @Test
    void theTypeDefaultComesNextAndThenTheSystemDefault() {
        DMSSession sys = system();
        // no type default yet: the system default (owner DELETE, world NONE)
        DMSSession s = as(ALICE);
        Document plain = newDocument(s, null);
        Acl got = aclOf(plain.getGuid());
        assertNotNull(got);
        assertEquals(Acl.SystemDefault, got.getName());
        // a template named default.Document becomes the type default
        Acl typeDefault = AclService.create(sys, Acl.TypeDefaultPrefix + "Document", "type default", true,
                java.util.List.of(new AclService.EntrySpec(com.hitorro.base.objects.AclEntry.AccessorType.WORLD, null, AclLevel.BROWSE,
                        java.util.EnumSet.noneOf(com.hitorro.base.objects.ExtendedPermit.class))));
        sys.commit();
        try {
            DMSSession s2 = as(ALICE);
            Document typed = newDocument(s2, null);
            assertEquals(typeDefault.getId(), aclOf(typed.getGuid()).getId());
            // a container ACL still wins over the type default
            Acl a = acl("inh-wins", "world", AclLevel.READ);
            String folder = container(a);
            DMSSession s3 = as(ALICE);
            Document inFolder = newDocument(s3, (Container) s3.getObjectFromGuid(folder));
            assertEquals(a.getId(), aclOf(inFolder.getGuid()).getId());
        } finally {
            DMSSession cleanup = system();
            cleanup.createUnsecuredQuery("delete from AclEntry e where e.acl.id = :i").setParameter("i", typeDefault.getId()).executeUpdate();
            cleanup.createUnsecuredQuery("update VersionableObject v set v.acl = null where v.acl.id = :i").setParameter("i", typeDefault.getId()).executeUpdate();
            cleanup.createUnsecuredQuery("delete from Acl a where a.id = :i").setParameter("i", typeDefault.getId()).executeUpdate();
            cleanup.commit();
        }
    }

    @Test
    void theSystemDefaultGivesTheOwnerEverythingAndTheWorldNothing() {
        DMSSession s = as(ALICE);
        Document d = newDocument(s, null);
        VersionableObject v = load(d.getGuid());
        assertEquals(Acl.SystemDefault, v.getAcl().getName());
        assertEquals("alice", v.getCreator() == null ? "alice" : v.getCreator());
        assertEquals(AclLevel.NONE, as(BOB).effectiveLevel(v));
    }

    @Test
    void aNewVersionCopiesAclAndOwnerAndLaterFolderChangesDoNotCascade() throws Exception {
        Acl a = acl("inh-copy", "world", AclLevel.DELETE);
        String folder = container(a);
        DMSSession s = as(ALICE);
        Document d = newDocument(s, (Container) s.getObjectFromGuid(folder));
        String v2 = newMinor(d.getGuid());
        assertEquals(a.getId(), aclOf(v2).getId());
        assertEquals(load(d.getGuid()).getOwner() == null ? null : load(d.getGuid()).getOwner().getId(),
                load(v2).getOwner() == null ? null : load(v2).getOwner().getId());
        // change the folder's ACL afterwards: the child keeps the one it got
        Acl other = acl("inh-other", "world", AclLevel.READ);
        DMSSession root = as(ADMIN);
        root.setAcl((VersionableObject) root.getObjectFromGuid(folder), AclServiceHelper.reload(root, other));
        root.commit();
        assertEquals(a.getId(), aclOf(d.getGuid()).getId());
        assertEquals(other.getId(), aclOf(folder).getId());
    }
}
