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

import com.hitorro.base.objects.Store;
import com.hitorro.base.objects.StoreType;
import com.hitorro.basedms.StoreUtil;
import com.hitorro.basedms.files.OrphanSweep;
import com.hitorro.basedms.files.SweepReport;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DMSSessionFactory;
import com.hitorro.util.commandandcontrol.Command;
import com.hitorro.util.commandandcontrol.CommandSession;
import com.hitorro.util.commandandcontrol.Response;
import com.hitorro.util.commandandcontrol.RestOperations;
import com.hitorro.util.commandandcontrol.ano.CommandArgument;
import com.hitorro.util.commandandcontrol.ano.CommandDef;
import com.hitorro.util.json.keys.StringProperty;
import tools.jackson.databind.JsonNode;

import java.io.File;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Scan a file store, identify files that no content object references and write a script that removes them. HITORRO-106:
 * this is a dry run of {@link OrphanSweep} (nothing is deleted); files younger than an hour are left out.
 */
@CommandDef(command = "dms.removeorphanedfiles",
        description = "Scan a file system, identify files that do not have a content object and generate a script to remove them")
public class RemoveOrphanedFiles extends Command {
    @CommandArgument(required = true)
    private StringProperty Filestore = new StringProperty("filestore", "filestore name", "");
    @CommandArgument(required = true)
    private StringProperty FileName = new StringProperty("outputfile", "output file name", "");

    public boolean execute(String rawValue, JsonNode args, Response response, CommandSession session, RestOperations operation) throws Exception {
        String file = FileName.apply(args);
        String store = Filestore.apply(args);
        File outFile = new File(file);
        if (outFile.isDirectory()) {
            this.writeSimpleError(response, "File provided is a directory", file);
            return true;
        }
        Store st = StoreUtil.getStore(store);
        if (st == null) {
            this.writeSimpleError(response, "Filestore %s does not exist", store);
            return true;
        }
        if (st.getStoreTypeType() != StoreType.File) {
            this.writeSimpleError(response, "Filestore %s is not a file store", store);
            return true;
        }
        DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        try {
            SweepReport report = OrphanSweep.run(s, false, OrphanSweep.DEFAULT_MIN_AGE, st.getName(), Integer.MAX_VALUE);
            Path root = com.hitorro.basedms.files.FileReaper.rootPathOf(st);
            try (PrintWriter pw = new PrintWriter(Files.newBufferedWriter(outFile.toPath(), StandardCharsets.UTF_8))) {
                pw.println("#Orphaned files script");
                String prefix = st.getName() + ":";
                for (String entry : report.sample()) {
                    pw.println("rm " + root.resolve(entry.substring(prefix.length())));
                }
            }
            this.writeSuccess(response, "scanned %s orphaned %s bytes %s", report.scanned(), report.orphanCount(), report.orphanBytes());
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(s);
        }
        return true;
    }
}
