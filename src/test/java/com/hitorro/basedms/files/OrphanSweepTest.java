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

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.Store;
import com.hitorro.basedms.StoreUtil;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

/** HITORRO-106: the admin orphan sweep. */
class OrphanSweepTest extends FileTestBase {
    @BeforeEach
    void setUp() throws Exception {
        useStore("sweep");
    }

    private SweepReport.StoreReport mine(SweepReport r) {
        return r.stores().stream().filter(s -> s.store().equals(store.getName())).findFirst().orElseThrow();
    }

    @Test
    void dryRunListsOnlyOldOrphansAndDeletesNothing() throws Exception {
        Path ref = file(store, "00/ref.bin", "referenced");
        Path o1 = file(store, "00/o1.bin", "12345");
        Path o2 = file(store, "01/02/o2.bin", "1234567");
        Path fresh = file(store, "00/fresh.bin", "new", Duration.ofMinutes(5));
        content(store, "00/ref.bin");
        SweepReport r = OrphanSweep.run(as(ADMIN), false);
        var m = mine(r);
        assertTrue(r.dryRun());
        assertEquals(2, m.orphanCount());
        assertEquals(12, m.orphanBytes());
        assertEquals(1, m.skippedTooNew());
        assertEquals(4, m.scanned());
        assertEquals(0, m.deletedCount());
        assertTrue(r.sample().contains(store.getName() + ":00/o1.bin"));
        assertTrue(r.sample().contains(store.getName() + ":01/02/o2.bin"));
        for (Path p : new Path[]{ref, o1, o2, fresh}) {
            assertTrue(Files.exists(p), p.toString());
        }
    }

    @Test
    void realRunRemovesExactlyTheOrphans() throws Exception {
        Path ref = file(store, "00/ref.bin", "referenced");
        Path o1 = file(store, "00/o1.bin", "12345");
        Path fresh = file(store, "00/fresh.bin", "new", Duration.ofMinutes(5));
        content(store, "00/ref.bin");
        var other = newStore("sweep-other");
        Path inOther = file(other, "00/o9.bin", "other store, also an orphan there");
        Path refOther = file(other, "00/r9.bin", "referenced in the other store");
        content(other, "00/r9.bin");
        var empty = newStore("sweep-empty");
        Path inEmpty = file(empty, "00/e1.bin", "a store the database references nothing of");
        SweepReport r = OrphanSweep.run(as(ADMIN), true);
        var m = mine(r);
        assertFalse(r.dryRun());
        assertEquals(1, m.orphanCount());
        assertEquals(1, m.deletedCount());
        assertEquals(5, m.deletedBytes());
        assertEquals(0, m.failedCount());
        assertFalse(Files.exists(o1));
        assertTrue(Files.exists(ref));
        assertTrue(Files.exists(fresh), "younger than the minimum age");
        assertFalse(Files.exists(inOther), "an old orphan in another file store is swept too");
        assertTrue(Files.exists(refOther));
        assertTrue(Files.exists(inEmpty), "a store none of whose files is referenced is refused, not wiped");
        assertEquals(java.util.List.of(empty.getName()), r.refusedStores());
        assertFalse(mine(r).refused());
        assertEquals(1, contentRows(storeGuid, "00/ref.bin"), "no rows are touched");
    }

    @Test
    void defaultAgeIsOneHour() throws Exception {
        file(store, "00/keep.bin", "x");
        content(store, "00/keep.bin");
        Path young = file(store, "00/y.bin", "x", Duration.ofMinutes(59));
        Path old = file(store, "00/o.bin", "x", Duration.ofMinutes(61));
        OrphanSweep.run(as(ADMIN), true);
        assertTrue(Files.exists(young));
        assertFalse(Files.exists(old));
        assertEquals(Duration.ofHours(1), OrphanSweep.DEFAULT_MIN_AGE);
    }

    @Test
    void explicitMinAgeOverload() throws Exception {
        file(store, "00/keep.bin", "x");
        content(store, "00/keep.bin");
        Path f = file(store, "00/m.bin", "x", Duration.ofMinutes(5));
        OrphanSweep.run(as(ADMIN), true, Duration.ofMinutes(10));
        assertTrue(Files.exists(f));
        OrphanSweep.run(as(ADMIN), true, Duration.ofMinutes(1));
        assertFalse(Files.exists(f));
    }

    @Test
    void aFileReferencedAfterTheScanSurvives() throws Exception {
        // the row appears while the sweep runs: simulated by a row written before the real run but unseen by a dry run
        Path f = file(store, "00/late.bin", "x");
        SweepReport dry = OrphanSweep.run(as(ADMIN), false);
        assertEquals(1, mine(dry).orphanCount());
        content(store, "00/late.bin");
        SweepReport real = OrphanSweep.run(as(ADMIN), true);
        assertEquals(0, mine(real).deletedCount());
        assertTrue(Files.exists(f));
        assertTrue(FileReaper.isReferenced(system(), storeGuid, "00/late.bin"));
    }

    @Test
    void symlinksAndEscapesAreNeverDeleted() throws Exception {
        Path outside = Files.writeString(dir.resolve("outside.txt"), "precious");
        Files.setLastModifiedTime(outside, java.nio.file.attribute.FileTime.from(java.time.Instant.now().minus(Duration.ofDays(3))));
        Path link = root(store).resolve("00/link.txt");
        Files.createDirectories(link.getParent());
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException | java.io.IOException e) {
            org.junit.jupiter.api.Assumptions.abort("no symlinks here");
        }
        Path dirLink = root(store).resolve("dirlink");
        Path outDir = Files.createDirectories(dir.resolve("outdir"));
        Path inDir = Files.writeString(outDir.resolve("x.txt"), "precious too");
        Files.setLastModifiedTime(inDir, java.nio.file.attribute.FileTime.from(java.time.Instant.now().minus(Duration.ofDays(3))));
        Files.createSymbolicLink(dirLink, outDir);
        SweepReport r = OrphanSweep.run(as(ADMIN), true);
        assertEquals(0, mine(r).orphanCount());
        assertTrue(Files.exists(outside));
        assertTrue(Files.exists(inDir));
        assertTrue(Files.isSymbolicLink(link));
    }

    @Test
    void pendingFailuresAreRetriedByARealRun() throws Exception {
        Path stuck = root(store).resolve("00/stuck.bin");
        Files.createDirectories(stuck);
        Path child = Files.writeString(stuck.resolve("c"), "x");
        deleteAndCommit(document("d", content(store, "00/stuck.bin")));
        assertEquals(1, pending());
        Files.delete(child);
        OrphanSweep.run(as(ADMIN), true);
        assertEquals(0, pending());
        assertFalse(Files.exists(stuck));
    }

    // ---- fail closed (review of HITORRO-106)

    @Test
    void aStoreWithNoReferencedFileIsRefusedNotWiped() throws Exception {
        // what a DMS pointed at an empty or wrong database sees: every file looks orphaned
        Path a = file(store, "00/a.bin", "a");
        Path b = file(store, "01/b.bin", "b");
        SweepReport dry = OrphanSweep.run(as(ADMIN), false);
        assertEquals(2, mine(dry).orphanCount(), "a dry run still lists them");
        assertFalse(mine(dry).refused());
        SweepReport real = OrphanSweep.run(as(ADMIN), true);
        assertTrue(mine(real).refused());
        assertEquals(0, mine(real).deletedCount());
        assertTrue(Files.exists(a) && Files.exists(b));
    }

    @Test
    void aNestedStoreRootIsLeftToItsOwnStore() throws Exception {
        file(store, "00/ref.bin", "r");
        content(store, "00/ref.bin");
        Path innerRoot = Files.createDirectories(root(store).resolve("inner"));
        DMSSession s = system();
        Store inner = new Store();
        inner.setName("inner-" + java.util.UUID.randomUUID());
        inner.setStoreType("Unmanaged");
        inner.setRootPath("file:" + innerRoot);
        inner.setDefaultStore(false);
        s.persist(inner);
        s.commit();
        StoreUtil.reset();
        Path theirs = Files.writeString(innerRoot.resolve("not-ours.txt"), "someone else's");
        Files.setLastModifiedTime(theirs, java.nio.file.attribute.FileTime.from(java.time.Instant.now().minus(Duration.ofDays(3))));
        SweepReport r = OrphanSweep.run(as(ADMIN), true);
        assertTrue(Files.exists(theirs), "files under another store's root are never swept from an outer store");
        assertEquals(0, mine(r).orphanCount());
    }

    @Test
    void aRowOfAnotherStoreSharingTheRootKeepsTheFile() throws Exception {
        file(store, "00/ref.bin", "r");
        content(store, "00/ref.bin");
        Path shared = file(store, "00/shared.bin", "named by a row of a second store on the same root");
        DMSSession s = system();
        Store twin = new Store();
        twin.setName("twin-" + java.util.UUID.randomUUID());
        twin.setStoreType("File");
        twin.setRootPath("file:" + root(store));
        twin.setDefaultStore(false);
        s.persist(twin);
        s.commit();
        StoreUtil.reset();
        content(StoreUtil.getStore(twin.getName()), "00/shared.bin");
        OrphanSweep.run(as(ADMIN), true);
        assertTrue(Files.exists(shared));
    }

    @Test
    void aRowWhoseStoreIsUnknownKeepsAFileOfTheSameName() throws Exception {
        file(store, "00/ref.bin", "r");
        content(store, "00/ref.bin");
        Path f = file(store, "00/renamed.bin", "its row names a store that no longer exists (renamed)");
        DMSSession s = system();
        Content c = SecurityTestSupport.content("c.txt");
        c.setStoreName("File:s:renamed-" + java.util.UUID.randomUUID());
        c.setFileName("/00/renamed.bin");
        s.persist(c);
        s.commit();
        OrphanSweep.run(as(ADMIN), true);
        assertTrue(Files.exists(f));
    }
}
