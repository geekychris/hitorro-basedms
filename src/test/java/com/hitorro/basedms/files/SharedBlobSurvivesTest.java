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

/** HITORRO-106: a blob that two rows name is only deleted with its last reference; the store is part of the identity. */
class SharedBlobSurvivesTest extends FileTestBase {
    @BeforeEach
    void setUp() throws Exception {
        useStore("shared");
    }

    @Test
    void twoContentRowsSameFile() throws Exception {
        Path f = file(store, "aa/bb/shared.bin", "x");
        String d1 = document("one", content(store, "aa/bb/shared.bin"));
        String d2 = document("two", content(store, "aa/bb/shared.bin"));
        deleteAndCommit(d1);
        assertTrue(Files.exists(f), "the second row still references it");
        assertEquals(0, pending(), "its pending record is dropped");
        assertEquals(1, contentRows(storeGuid, "aa/bb/shared.bin"));
        deleteAndCommit(d2);
        assertFalse(Files.exists(f));
    }

    @Test
    void sameNameInAnotherStoreIsNotTheSameBlob() throws Exception {
        var other = newStore("shared-other");
        Path mine = file(store, "aa/same.bin", "x");
        Path theirs = file(other, "aa/same.bin", "y");
        String keep = document("keep", content(other, "aa/same.bin"));
        deleteAndCommit(document("gone", content(store, "aa/same.bin")));
        assertFalse(Files.exists(mine));
        assertTrue(Files.exists(theirs), "a reference in another store does not count, and is not deleted");
        assertNotNull(keep);
    }
}
