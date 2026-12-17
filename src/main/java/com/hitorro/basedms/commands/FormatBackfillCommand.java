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
        this.writeSuccess(response, "Format backfill: %s contents got a format, %s content types have no format", n[0], n[1]);
        return true;
    }

    /** The MIME type a content type literal stands for: the part after the soft guid prefix, else via the cache. */
    static String mimeOf(String literal) {
        int i = literal.indexOf(":s:");
        if (i >= 0) {
            return literal.substring(i + 3);
        }
        com.hitorro.base.objects.ContentType ct = com.hitorro.basedms.cache.ContentTypeCache.getCache().getContentTypeByGuid(literal);
        return ct == null ? null : ct.getMimeType();
    }

    /** @return {contents updated, content types left without a format} */
    public static int[] backfill() {
        DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        try {
            com.hitorro.basedms.rendition.FormatSeeder.seed(s);
            s.commit();
            int[] n = {0, 0};
            s.doJdbcWork(c -> {
                // contentTypeLiteral holds the soft guid of the content type ("03:s:application/pdf"), so the MIME type is
                // read from it, not from a join with the ContentType table
                try (var literals = c.prepareStatement("select distinct contentTypeLiteral from Content where format_id is null and contentTypeLiteral is not null");
                     var formats = c.prepareStatement("select min(f.id) from format f where lower(f.mimeType) = ?");
                     var upd = c.prepareStatement("update Content set format_id = ? where contentTypeLiteral = ? and format_id is null")) {
                    java.util.List<String> todo = new java.util.ArrayList<>();
                    try (var rs = literals.executeQuery()) {
                        while (rs.next()) {
                            todo.add(rs.getString(1));
                        }
                    }
                    for (String literal : todo) {
                        String mime = mimeOf(literal);
                        Long fid = null;
                        if (mime != null) {
                            formats.setString(1, mime.toLowerCase(java.util.Locale.ROOT));
                            try (var fr = formats.executeQuery()) {
                                if (fr.next()) {
                                    long v = fr.getLong(1);
                                    fid = fr.wasNull() ? null : v;
                                }
                            }
                        }
                        if (fid == null) {
                            n[1]++;
                            continue;
                        }
                        upd.setLong(1, fid);
                        upd.setString(2, literal);
                        n[0] += upd.executeUpdate();
                    }
                } catch (java.sql.SQLException e) {
                    throw new IllegalStateException("format backfill failed: " + e.getMessage(), e);
                }
                return null;
            });
            s.commit();
            // HITORRO-97: what has no MIME type that maps to a format gets the one its file extension stands for
            for (Object[] row : s.createQuery("select c.id, c.originalFileName, c.fileName from Content c where c.format is null", Object[].class).list()) {
                String name = row[1] != null ? (String) row[1] : (String) row[2];
                com.hitorro.base.objects.Format f = com.hitorro.basedms.rendition.FormatService.forFileName(s, name);
                if (f != null) {
                    com.hitorro.base.objects.Content c = (com.hitorro.base.objects.Content) s.getSingleObjectById(com.hitorro.base.objects.Content.class, (Long) row[0]);
                    c.setFormat(f);
                    n[0]++;
                }
            }
            s.commit();
            return n;
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(s);
        }
    }
}
