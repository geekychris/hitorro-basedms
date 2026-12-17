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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** HITORRO-106: deleting a document removes its files after the commit; versions that share a content keep it. */
class FileDeleteAfterCommitTest extends FileTestBase {
    @BeforeEach
    void setUp() throws Exception {
        useStore("del");
    }

    @Test
    void deleteRemovesFileRowAndQueueEntry() throws Exception {
        Path f = file(store, "00/01/a.bin", "hello");
        Content c = content(store, "00/01/a.bin");
        String g = document("d", c);
        assertTrue(Files.exists(f));
        deleteAndCommit(g);
        assertFalse(Files.exists(f), "the file is gone");
        assertEquals(0, contentRows(storeGuid, "00/01/a.bin"), "the content row is gone");
        assertEquals(0, pending(), "nothing left to retry");
    }

    @Test
    void versionsSharingAContentKeepItUntilTheLastGoes() throws Exception {
        Path f = file(store, "00/02/b.bin", "shared");
        Content c = content(store, "00/02/b.bin");
        String v1 = document("d", c);
        String v2 = newVersion(v1);
        deleteAndCommit(v1);
        assertTrue(Files.exists(f), "the other version still uses it");
        assertEquals(1, contentRows(storeGuid, "00/02/b.bin"));
        assertEquals(0, pending());
        deleteAndCommit(v2);
        assertFalse(Files.exists(f));
        assertEquals(0, contentRows(storeGuid, "00/02/b.bin"));
        assertEquals(0, pending());
    }

    @Test
    void renditionFilesGoWithTheirContent() throws Exception {
        Path f = file(store, "00/03/p.bin", "primary");
        Path r = file(store, "00/03/r.bin", "rendition");
        Content c = content(store, "00/03/p.bin");
        rendition(store, c.getId(), "00/03/r.bin", "thumb");
        String g = document("d", c);
        deleteAndCommit(g);
        assertFalse(Files.exists(f));
        assertFalse(Files.exists(r), "the rendition file goes too");
        assertEquals(0, contentRows(storeGuid, "00/03/r.bin"));
    }

    @Test
    void otherStoresAreNotTouched() throws Exception {
        var other = newStore("other");
        Path inOther = file(other, "00/01/a.bin", "x");
        Path f = file(store, "00/01/a.bin", "hello");
        deleteAndCommit(document("d", content(store, "00/01/a.bin")));
        assertFalse(Files.exists(f));
        assertTrue(Files.exists(inOther));
    }
}
