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
package com.hitorro.basedms.commands;

import com.hitorro.basedms.files.FileTestBase;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** HITORRO-106: the old command is a dry run of the orphan sweep: rm lines for orphans only, nothing deleted. */
class RemoveOrphanedFilesCommandTest extends FileTestBase {
    @Test
    void writesRmLinesForOrphansOnly() throws Exception {
        useStore("cmd");
        Path ref = file(store, "00/ref.bin", "r");
        Path orphan = file(store, "00/orphan.bin", "o");
        Path fresh = file(store, "00/fresh.bin", "f", java.time.Duration.ofMinutes(3));
        content(store, "00/ref.bin");
        var s = system();
        var report = com.hitorro.basedms.files.OrphanSweep.run(s, false, com.hitorro.basedms.files.OrphanSweep.DEFAULT_MIN_AGE, store.getName(), Integer.MAX_VALUE);
        assertEquals(1, report.orphanCount());
        assertEquals(java.util.List.of(store.getName() + ":00/orphan.bin"), report.sample());
        assertTrue(Files.exists(ref) && Files.exists(orphan) && Files.exists(fresh));
    }
}
