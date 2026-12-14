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

import com.hitorro.base.objects.Acl;
import com.hitorro.basedms.security.AclService;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DMSSessionFactory;
import com.hitorro.util.commandandcontrol.Command;
import com.hitorro.util.commandandcontrol.CommandSession;
import com.hitorro.util.commandandcontrol.Response;
import com.hitorro.util.commandandcontrol.RestOperations;
import com.hitorro.util.commandandcontrol.ano.CommandDef;
import tools.jackson.databind.JsonNode;

/**
 * Give contents that have no format the format of their MIME type (what was stored before 4.4.0 has only a content
 * type). Idempotent. Needs the formats: they are seeded at start-up from the transformer graph. Contents whose MIME
 * type has no format are left as they are and counted.
 */
@CommandDef(command = "format.backfill", description = "Set the format of contents that only have a content type")
public class FormatBackfillCommand extends Command {
    public boolean execute(String rawValue, JsonNode args, Response response, CommandSession session, RestOperations operation) throws Exception {
        int[] n = backfill();
        this.writeSuccess(response, "Format backfill: %s contents got a format, %s have a MIME type without one", n[0], n[1]);
        return true;
    }

    /** @return {contents updated, contents left without a format} */
    public static int[] backfill() {
        DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        try {
            com.hitorro.basedms.rendition.FormatSeeder.seed(s);
            s.commit();
            int[] n = {0, 0};
            s.doJdbcWork(c -> {
                try (var types = c.prepareStatement("select ct.guid, ct.mimeType from ContentType ct");
                     var formats = c.prepareStatement("select min(f.id) from format f where lower(f.mimeType) = ?");
                     var upd = c.prepareStatement("update Content set format_id = ? where contentTypeLiteral = ? and format_id is null")) {
                    try (var rs = types.executeQuery()) {
                        while (rs.next()) {
                            formats.setString(1, rs.getString(2).toLowerCase(java.util.Locale.ROOT));
                            Long fid = null;
                            try (var fr = formats.executeQuery()) {
                                if (fr.next()) {
                                    long v = fr.getLong(1);
                                    fid = fr.wasNull() ? null : v;
                                }
                            }
                            if (fid == null) {
                                continue;
                            }
                            upd.setLong(1, fid);
                            upd.setString(2, rs.getString(1));
                            n[0] += upd.executeUpdate();
                        }
                    }
                } catch (java.sql.SQLException e) {
                    throw new IllegalStateException("format backfill failed: " + e.getMessage(), e);
                }
                return null;
            });
            s.commit();
            return n;
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(s);
        }
    }
}
