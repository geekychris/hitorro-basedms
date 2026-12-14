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
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.security.LabelService;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.base.objects.AclLevel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Symbolic labels: movable, unique per tree, reserved names, access, re-homing on delete. */
class VersionLabelTest extends AclTestBase {

    private long rows(String root, String label) {
        DMSSession s = system();
        return s.createUnsecuredQuery("select count(l) from VersionLabel l where l.canonicalGuid = :g and l.label = :l", Long.class)
                .setParameter("g", root).setParameter("l", label).uniqueResult();
    }

    @Test
    void assignMovesTheLabelAndIsIdempotent() throws Exception {
        String v1 = newRoot("labels");
        String v2 = newMinor(v1);
        DMSSession s = system();
        LabelService.assignLabel(s, (VersionableObject) s.getObjectFromGuid(v1), "approved");
        s.commit();
        assertEquals(v1, labelled(v1, "approved"));
        // the same again changes nothing and is not audited a second time
        s = system();
        LabelService.assignLabel(s, (VersionableObject) s.getObjectFromGuid(v1), "approved");
        s.commit();
        assertEquals(1, rows(v1, "approved"));
        assertEquals(1, system().listAudit((VersionableObject) system().getObjectFromGuid(v1)).stream()
                .filter(e -> e.getAction().equals(AuditEvent.LabelAssign)).count());
        // assigning it to another version moves it
        s = system();
        LabelService.assignLabel(s, (VersionableObject) s.getObjectFromGuid(v2), "approved");
        s.commit();
        assertEquals(v2, labelled(v1, "approved"));
        assertEquals(1, rows(v1, "approved"));
        assertEquals(java.util.Set.of("CURRENT", "LATEST", "approved"), new java.util.HashSet<>(LabelService.labelsOf(system(), load(v2))));
        // removing
        s = system();
        assertTrue(LabelService.removeLabel(s, (VersionableObject) s.getObjectFromGuid(v2), "approved"));
        s.commit();
        assertNull(labelled(v1, "approved"));
    }

    @Test
    void currentAndLatestAreReservedForUsers() throws Exception {
        String v1 = newRoot("reserved");
        DMSSession s = system();
        VersionableObject v = (VersionableObject) s.getObjectFromGuid(v1);
        for (String name : new String[]{"CURRENT", "LATEST", "current", "Latest"}) {
            assertThrows(IllegalArgumentException.class, () -> LabelService.assignLabel(s, v, name), name);
            assertThrows(IllegalArgumentException.class, () -> LabelService.removeLabel(s, v, name), name);
        }
        assertThrows(IllegalArgumentException.class, () -> LabelService.assignLabel(s, v, "has space"));
    }

    @Test
    void twoVersionsCanNeverShareALabelInOneTree() throws Exception {
        String v1 = newRoot("unique");
        String v2 = newMinor(v1);
        DMSSession s = system();
        LabelService.assignLabel(s, (VersionableObject) s.getObjectFromGuid(v1), "final");
        s.commit();
        // behind the service's back: the database refuses a second row for the same tree and label
        DMSSession raw = system();
        Long id2 = load(v2).getId();
        assertThrows(RuntimeException.class, () -> {
            raw.doJdbcWork(c -> {
                try (var ps = c.prepareStatement("insert into version_label (canonicalGuid, label, version_id) values (?, ?, ?)")) {
                    ps.setString(1, v1);
                    ps.setString(2, "final");
                    ps.setLong(3, id2);
                    ps.executeUpdate();
                } catch (java.sql.SQLException e) {
                    throw new IllegalStateException(e);
                }
                return null;
            });
        });
        raw.rollback();
        assertEquals(1, rows(v1, "final"));
    }

    @Test
    void twoThreadsAssigningTheSameLabelEndWithOneRow() throws Exception {
        String v1 = newRoot("race");
        String v2 = newMinor(v1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<?>> fs = new java.util.ArrayList<>();
            for (String target : new String[]{v1, v2}) {
                fs.add(pool.submit(() -> {
                    DMSSession s = newSession();
                    try {
                        VersionableObject v = (VersionableObject) s.getObjectFromGuid(target);
                        go.await();
                        LabelService.assignLabel(s, v, "race");
                        s.commit();
                        return null;
                    } finally {
                        s.rollbackAndClose();
                    }
                }));
            }
            go.countDown();
            for (Future<?> f : fs) {
                f.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, rows(v1, "race"));
    }

    @Test
    void assigningALabelNeedsVersionOnTheObject() throws Exception {
        Acl readOnly = acl("labels-ro", "world", AclLevel.WRITE);
        Acl canVersion = acl("labels-v", "world", AclLevel.VERSION);
        var d1 = doc("ro", "r1", readOnly, "system");
        var d2 = doc("v", "r1", canVersion, "system");
        DMSSession s = as(CAROL);
        // WRITE includes VERSION: both work
        LabelService.assignLabel(s, (VersionableObject) s.getObjectFromGuid(d1.getGuid()), "x");
        LabelService.assignLabel(s, (VersionableObject) s.getObjectFromGuid(d2.getGuid()), "x");
        s.rollback();
        Acl readOnly2 = acl("labels-read", "world", AclLevel.RELATE);
        var d3 = doc("relate", "r1", readOnly2, "system");
        DMSSession s2 = as(CAROL);
        VersionableObject o3 = (VersionableObject) s2.getObjectFromGuid(d3.getGuid());
        assertThrows(AccessDeniedException.class, () -> LabelService.assignLabel(s2, o3, "x"));
        assertThrows(AccessDeniedException.class, () -> LabelService.removeLabel(s2, o3, "x"));
    }

    @Test
    void aMissingCurrentRowFallsBackToTheHead() throws Exception {
        String v1 = newRoot("legacy");
        String v2 = newMinor(v1);
        DMSSession s = system();
        s.createUnsecuredQuery("delete from VersionLabel l where l.canonicalGuid = :g").setParameter("g", v1).executeUpdate();
        s.commit();
        assertEquals(v2, labelled(v1, "CURRENT"), "no CURRENT row: the head of the main line");
        assertEquals(v2, labelled(v1, "LATEST"));
    }

    @Test
    void deletingTheCurrentVersionMovesCurrentToTheNewHeadAndReportsDroppedLabels() throws Exception {
        String v1 = newRoot("rehome");
        String v2 = newMinor(v1);
        String v3 = newMinor(v2);
        DMSSession s = system();
        LabelService.assignLabel(s, (VersionableObject) s.getObjectFromGuid(v3), "reviewed");
        s.commit();
        assertEquals(v3, labelled(v1, "CURRENT"));
        DMSSession d = system();
        VersionableObject target = (VersionableObject) d.getObjectFromGuid(v3);
        var report = target.unlinkFromVersionTreeReport(d);
        assertEquals(List.of("reviewed"), report.droppedLabels());
        assertEquals(v2, report.newCurrent().getGuid());
        d.delete(target);   // unlinks once more: nothing left to move
        d.commit();
        assertEquals(v2, labelled(v1, "CURRENT"));
        assertNull(labelled(v1, "reviewed"));
        assertEquals(1, rows(v1, "CURRENT"));
    }
}
