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
package com.hitorro.basedms.db;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.Permission;
import com.hitorro.basedms.security.AclService;
import com.hitorro.basedms.security.AuditService;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DMSSessionFactory;
import com.hitorro.util.core.Log;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Brings a database written by 4.2.0 up to what 4.3.0 expects. Runs at start next to {@link PasswordMigration} (the
 * columns and tables themselves come from hbm2ddl, all of them nullable or new, so 4.2.0 still runs on the result).
 * Idempotent: every step only touches rows that have not been migrated, so it can be repeated or interrupted, and it
 * never changes a row that already has an ACL.
 * <ol>
 *   <li>creates the system ACLs {@code sys.default} and {@code sys.user} and the {@code view_audit} permission;</li>
 *   <li>puts a {@code CURRENT} label on the head of the main line of every version tree that has none (a version
 *       tree of one version in a single statement, longer ones by walking {@code nextVersion});</li>
 *   <li>sets {@code owner_id} from {@code creator} where a user of that name exists;</li>
 *   <li>puts users on {@code sys.user}, owned by themselves.</li>
 * </ol>
 * Objects without an ACL keep the phase 1 realm rule; {@code AclBackfillCommand} converts them when an operator wants
 * to retire it.
 */
public class Phase2Migration {
    /** System property: {@code false} switches the automatic run at startup off. */
    public static final String EnabledProperty = "hitorro.dms.migrate-phase2";
    private static final int Chunk = 5_000;
    private static final String InsertSingleVersionHeads = "insert into version_label (canonicalGuid, label, version_id) "
            + "select v.canonicalGuid, 'CURRENT', v.system_id from versionable_object v "
            + "where v.nextVersion is null and v.parentVersion is null and v.branchVersion is null "
            + "and not exists (select 1 from version_label l where l.canonicalGuid = v.canonicalGuid and l.label = 'CURRENT')";
    private static final String RootsWithoutCurrent = "select r.system_id, r.guid from versionable_object r "
            + "where r.parentVersion is null and r.guid = r.canonicalGuid "
            + "and not exists (select 1 from version_label l where l.canonicalGuid = r.canonicalGuid and l.label = 'CURRENT')";
    private static final String SetOwners = "update versionable_object set owner_id = "
            + "(select min(u.system_id) from user_t u where u.name = versionable_object.creator) "
            + "where owner_id is null and creator is not null and system_id between ? and ? "
            + "and exists (select 1 from user_t u2 where u2.name = versionable_object.creator)";
    private static final String UsersToSysUser = "update versionable_object set acl_id = ?, owner_id = system_id "
            + "where acl_id is null and system_id in (select u.system_id from user_t u)";

    /** What a run did. */
    public record Result(int currentLabels, int owners, int users) {
        public boolean changedAnything() {
            return currentLabels + owners + users > 0;
        }
    }

    public static boolean isEnabled() {
        return !"false".equalsIgnoreCase(System.getProperty(EnabledProperty, "true").trim());
    }

    public static void runAtStartup() {
        if (isEnabled()) {
            new Phase2Migration().run();
        }
    }

    public Result run() {
        DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        try {
            ensureSystemObjects(s);
            s.commit();
            int[] counts = new int[3];
            s.doJdbcWork(c -> {
                try {
                    counts[0] = currentLabels(c);
                    counts[1] = owners(c);
                    counts[2] = users(c, aclId(c, Acl.SystemUser));
                } catch (SQLException e) {
                    throw new IllegalStateException("phase 2 migration failed: " + e.getMessage(), e);
                }
                return null;
            });
            s.commit();
            Result r = new Result(counts[0], counts[1], counts[2]);
            Log.util.info("Phase 2 migration: %s CURRENT labels, %s owners and %s users set", r.currentLabels(), r.owners(), r.users());
            return r;
        } catch (RuntimeException e) {
            s.rollback();
            throw e;
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(s);
        }
    }

    private static void ensureSystemObjects(DMSSession s) {
        AclService.ensureSystemAcls(s);
        Permission p = s.createUnsecuredQuery("from Permission p where p.name = :n", Permission.class)
                .setParameter("n", AuditService.ViewAuditPermission).uniqueResult();
        if (p == null) {
            p = new Permission();
            p.setName(AuditService.ViewAuditPermission);
            p.setDescription("list the audit trail of objects");
            s.persist(p);
        }
    }

    private static long aclId(Connection c, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("select id from acl where name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("system ACL " + name + " is missing");
                }
                return rs.getLong(1);
            }
        }
    }

    /** CURRENT on the head of the main line of every tree that has no CURRENT. */
    private static int currentLabels(Connection c) throws SQLException {
        int n = 0;
        // one-version trees: the version is the head
        try (PreparedStatement ps = c.prepareStatement(InsertSingleVersionHeads)) {
            n += ps.executeUpdate();
        }
        // longer trees: walk from the root along nextVersion
        List<long[]> roots = new ArrayList<>();
        List<String> guids = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(RootsWithoutCurrent);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                roots.add(new long[]{rs.getLong(1)});
                guids.add(rs.getString(2));
            }
        }
        try (PreparedStatement next = c.prepareStatement("select nextVersion from versionable_object where system_id = ?");
             PreparedStatement ins = c.prepareStatement("insert into version_label (canonicalGuid, label, version_id) values (?, 'CURRENT', ?)")) {
            for (int i = 0; i < roots.size(); i++) {
                long head = roots.get(i)[0];
                for (int guard = 0; guard < 1_000_000; guard++) {
                    next.setLong(1, head);
                    long nx = 0;
                    try (ResultSet rs = next.executeQuery()) {
                        if (rs.next()) {
                            nx = rs.getLong(1);
                            if (rs.wasNull()) {
                                nx = 0;
                            }
                        }
                    }
                    if (nx == 0) {
                        break;
                    }
                    head = nx;
                }
                ins.setString(1, guids.get(i));
                ins.setLong(2, head);
                n += ins.executeUpdate();
            }
        }
        return n;
    }

    /** owner_id from creator where a user of that name exists, in id ranges. */
    private static int owners(Connection c) throws SQLException {
        long min = 0, max = 0;
        try (PreparedStatement ps = c.prepareStatement("select min(system_id), max(system_id) from versionable_object");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                min = rs.getLong(1);
                max = rs.getLong(2);
            }
        }
        int n = 0;
        try (PreparedStatement ps = c.prepareStatement(SetOwners)) {
            for (long from = min; from <= max; from += Chunk) {
                ps.setLong(1, from);
                ps.setLong(2, from + Chunk - 1);
                n += ps.executeUpdate();
            }
        }
        return n;
    }

    /** Users are visible to themselves and administrators only. */
    private static int users(Connection c, long sysUserAcl) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(UsersToSysUser)) {
            ps.setLong(1, sysUserAcl);
            return ps.executeUpdate();
        }
    }
}
