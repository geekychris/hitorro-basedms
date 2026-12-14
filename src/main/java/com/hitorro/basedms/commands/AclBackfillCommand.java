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
 * Give every object that has no ACL (everything stored before 4.3.0) the system default ACL, {@code sys.default}: the
 * owner may do everything, the world nothing. Until this has run, such objects keep the phase 1 rule (same realm: read,
 * write, delete). <b>Run it only when you want that rule retired</b>: afterwards only an object's owner, the
 * administrators and what the ACL grants can reach it, and objects whose owner could not be worked out from their
 * creator are reachable by administrators only. Idempotent, and it never touches a row that has an ACL.
 */
@CommandDef(command = "acl.backfill", description = "Give objects without an ACL the system default ACL (retires the phase 1 realm rule for them)")
public class AclBackfillCommand extends Command {
    public boolean execute(String rawValue, JsonNode args, Response response, CommandSession session, RestOperations operation) throws Exception {
        int n = backfill();
        this.writeSuccess(response, "ACL backfill: %s objects got %s", n, Acl.SystemDefault);
        return true;
    }

    /** @return the number of objects that were given the default ACL */
    public static int backfill() {
        DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        try {
            long id = AclService.ensureSystemDefault(s).getId();
            s.commit();
            int[] n = {0};
            s.doJdbcWork(c -> {
                try (var ps = c.prepareStatement("update versionable_object set acl_id = ? where acl_id is null")) {
                    ps.setLong(1, id);
                    n[0] = ps.executeUpdate();
                } catch (java.sql.SQLException e) {
                    throw new IllegalStateException("ACL backfill failed: " + e.getMessage(), e);
                }
                return null;
            });
            s.commit();
            return n[0];
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(s);
        }
    }
}
