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
import com.hitorro.base.objects.PendingFileDelete;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** HITORRO-106: a file that cannot be deleted does not fail or undo the delete; it is recorded and retried. */
class FileDeleteFailureRetryTest extends FileTestBase {
    @BeforeEach
    void setUp() throws Exception {
        useStore("fail");
    }

    @Test
    void failedFileDeleteKeepsTheDeleteAndIsRetried() throws Exception {
        // a non-empty directory where the file should be: deleting it fails
        Path stuck = root(store).resolve("00/stuck.bin");
        Files.createDirectories(stuck);
        Path inside = Files.writeString(stuck.resolve("child"), "x");
        Content c = content(store, "00/stuck.bin");
        String g = document("d", c);

        assertDoesNotThrow(() -> deleteAndCommit(g));
        assertEquals(0, contentRows(storeGuid, "00/stuck.bin"), "the rows are deleted");
        assertNull(system().getObjectFromGuid(g));
        assertEquals(1, pending());
        PendingFileDelete p = onlyPending();
        assertEquals(1, p.getAttempts());
        assertNotNull(p.getLastError());

        Files.delete(inside);   // the fault is cleared
        assertEquals(1, FileReaper.retryPending());
        assertFalse(Files.exists(stuck));
        assertEquals(0, pending());
        assertEquals(0, FileReaper.retryPending(), "a second retry has nothing to do");
    }

    @Test
    void aStillFailingFileStaysQueuedAndCountsAttempts() throws Exception {
        Path stuck = root(store).resolve("00/stuck2.bin");
        Files.createDirectories(stuck);
        Files.writeString(stuck.resolve("child"), "x");
        deleteAndCommit(document("d", content(store, "00/stuck2.bin")));
        assertEquals(0, FileReaper.retryPending());
        assertEquals(2, onlyPending().getAttempts());
    }

    @Test
    void anAlreadyMissingFileIsSuccess() throws Exception {
        deleteAndCommit(document("d", content(store, "00/never-written.bin")));
        assertEquals(0, pending());
    }

    @Test
    void namesThatLeaveTheRootAreRefused() throws Exception {
        Path outside = Files.writeString(dir.resolve("outside.txt"), "keep");
        Content c = content(store, "../../" + dir.relativize(outside));
        deleteAndCommit(document("d", c));
        assertTrue(Files.exists(outside));
        assertEquals(1, pending(), "recorded as a failure, never deleted");
    }

    @Test
    void aSymbolicLinkIsNeverDeleted() throws Exception {
        Path outside = Files.writeString(dir.resolve("precious.txt"), "keep");
        Path link = root(store).resolve("00/link.bin");
        Files.createDirectories(link.getParent());
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException | java.io.IOException e) {
            org.junit.jupiter.api.Assumptions.abort("no symlinks here");
        }
        deleteAndCommit(document("d", content(store, "00/link.bin")));
        assertTrue(Files.isSymbolicLink(link));
        assertTrue(Files.exists(outside));
        assertEquals(1, pending(), "recorded as a failure");
    }

    @Test
    void aDirectoryLinkInsideTheRootDoesNotLeadOut() throws Exception {
        Path outDir = Files.createDirectories(dir.resolve("elsewhere"));
        Path victim = Files.writeString(outDir.resolve("v.bin"), "keep");
        try {
            Files.createSymbolicLink(root(store).resolve("ln"), outDir);
        } catch (UnsupportedOperationException | java.io.IOException e) {
            org.junit.jupiter.api.Assumptions.abort("no symlinks here");
        }
        deleteAndCommit(document("d", content(store, "ln/v.bin")));
        assertTrue(Files.exists(victim));
        assertEquals(1, pending());
    }

    @Test
    void aRowOfAnotherStoreWithTheSameRootKeepsTheFile() throws Exception {
        Path f = Files.writeString(Files.createDirectories(root(store).resolve("00")).resolve("twin.bin"), "x");
        var s = system();
        var twin = new com.hitorro.base.objects.Store();
        twin.setName("twin-" + java.util.UUID.randomUUID());
        twin.setStoreType("File");
        twin.setRootPath("file:" + root(store));
        twin.setDefaultStore(false);
        s.persist(twin);
        s.commit();
        com.hitorro.basedms.StoreUtil.reset();
        content(com.hitorro.basedms.StoreUtil.getStore(twin.getName()), "00/twin.bin");
        deleteAndCommit(document("d", content(store, "00/twin.bin")));
        assertTrue(Files.exists(f), "still named by the twin store's row");
        assertEquals(0, pending());
    }
}
