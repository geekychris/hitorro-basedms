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

import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.FolderMigrationLog;
import com.hitorro.basedms.folder.FolderService;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DMSSessionFactory;
import com.hitorro.util.core.Log;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Brings the folders of a database written by 4.3.0 up to what 4.4.0 expects (a tree with paths). Runs at start next
 * to {@link Phase2Migration}; the columns and tables come from hbm2ddl (all of them nullable or new), this does what
 * hbm2ddl cannot:
 * <ol>
 *   <li>widens {@code Folder.name} from 20 to 255 characters (hbm2ddl update never widens a column);</li>
 *   <li>creates the unique index on {@code path_hash} and the path and parent indexes when they are missing;</li>
 *   <li>gives every folder without a path a place in the tree. A folder with {@code isRootLevel} is a cabinet. Any
 *       other folder goes under the folder it is linked into (4.3.0 built nesting with {@code containers}; the lowest
 *       id wins when there are several), else under its owning container if that is a folder, else under a cabinet
 *       called {@code Legacy}. A folder whose chain of parents loops, or whose path would be too long, goes under
 *       Legacy too. Two siblings with the same name (ignoring case) get " (2)", " (3)", ... appended.</li>
 * </ol>
 * Every decision is a row of {@code folder_migration_log}. Idempotent: folders that have a path are not touched, so a
 * second run changes nothing, and an interrupted run continues. Objects other than folders are not touched: they keep
 * their owning container and links.
 */
public class FolderMigration {
    /** System property: {@code false} switches the automatic run at startup off. */
    public static final String EnabledProperty = "hitorro.dms.migrate-phase3";
    public static final String LegacyName = "Legacy";
    private static final int Batch = 1000;
    private static final long LegacyMarker = -1L;

    /** What a run did. */
    public record Result(int cabinets, int nested, int legacy, int renamed, boolean widened, int indexes) {
        public boolean changedAnything() {
            return cabinets + nested + legacy + renamed + indexes > 0 || widened;
        }
    }

    private record Row(long id, String name, boolean root, Long parent, String path, Long owning) {
    }

    private static final class Plan {
        final long id;
        String name;
        final String originalName;
        Long parent;        // null: cabinet, LegacyMarker: the legacy cabinet
        boolean fromLink;
        String path;

        Plan(Row r) {
            id = r.id();
            name = r.name();
            originalName = r.name();
        }
    }

    public static boolean isEnabled() {
        return !"false".equalsIgnoreCase(System.getProperty(EnabledProperty, "true").trim());
    }

    public static void runAtStartup() {
        if (isEnabled()) {
            new FolderMigration().run();
        }
    }

    public Result run() {
        DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        try {
            boolean[] widened = {false};
            int[] indexes = {0};
            s.doJdbcWork(c -> {
                try {
                    widened[0] = widenName(c);
                    indexes[0] = ensureIndexes(c);
                } catch (SQLException e) {
                    throw new IllegalStateException("folder migration failed: " + e.getMessage(), e);
                }
                return null;
            });
            s.commit();
            List<Row> rows = new ArrayList<>();
            Map<Long, Long> linkParent = new HashMap<>();
            s.doJdbcWork(c -> {
                try {
                    rows.addAll(readFolders(c));
                    linkParent.putAll(readLinks(c));
                } catch (SQLException e) {
                    throw new IllegalStateException("folder migration failed: " + e.getMessage(), e);
                }
                return null;
            });
            List<Row> pendingRows = rows.stream().filter(r -> r.path() == null).toList();
            if (pendingRows.isEmpty()) {
                return new Result(0, 0, 0, 0, widened[0], indexes[0]);
            }
            List<String[]> log = new ArrayList<>();   // folder id, name, action, detail
            Map<Long, Plan> plans = plan(rows, pendingRows, linkParent, log);
            long legacyId = legacyCabinet(s, rows, plans);
            s.commit();
            Result r = apply(s, rows, plans, legacyId, log, widened[0], indexes[0]);
            s.commit();
            Log.util.info("Folder migration: %s cabinets, %s nested, %s under Legacy, %s renamed", r.cabinets(), r.nested(), r.legacy(), r.renamed());
            return r;
        } catch (RuntimeException e) {
            s.rollback();
            throw e;
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(s);
        }
    }

    // ---- schema

    private static String tableName(Connection c, String wanted) throws SQLException {
        DatabaseMetaData md = c.getMetaData();
        try (ResultSet rs = md.getTables(c.getCatalog(), c.getSchema(), "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                if (wanted.equalsIgnoreCase(rs.getString("TABLE_NAME"))) {
                    return rs.getString("TABLE_NAME");
                }
            }
        }
        throw new IllegalStateException("table " + wanted + " does not exist");
    }

    private static boolean widenName(Connection c) throws SQLException {
        DatabaseMetaData md = c.getMetaData();
        String table = tableName(c, "Folder");
        int size = -1;
        try (ResultSet rs = md.getColumns(c.getCatalog(), c.getSchema(), table, "%")) {
            while (rs.next()) {
                if ("name".equalsIgnoreCase(rs.getString("COLUMN_NAME"))) {
                    size = rs.getInt("COLUMN_SIZE");
                }
            }
        }
        if (size < 0 || size >= Folder.MaxNameLength) {
            return false;
        }
        String product = md.getDatabaseProductName().toLowerCase(Locale.ROOT);
        String sql;
        if (product.contains("mysql") || product.contains("mariadb")) {
            sql = "alter table " + table + " modify column name varchar(" + Folder.MaxNameLength + ") not null";
        } else if (product.contains("postgres")) {
            sql = "alter table " + table + " alter column name type varchar(" + Folder.MaxNameLength + ")";
        } else {
            sql = "alter table " + table + " alter column name set data type varchar(" + Folder.MaxNameLength + ")";
        }
        try (Statement st = c.createStatement()) {
            st.execute(sql);
        }
        return true;
    }

    private static int ensureIndexes(Connection c) throws SQLException {
        String table = tableName(c, "Folder");
        Set<String> have = new HashSet<>();
        try (ResultSet rs = c.getMetaData().getIndexInfo(c.getCatalog(), c.getSchema(), table, false, false)) {
            while (rs.next()) {
                String n = rs.getString("INDEX_NAME");
                if (n != null) {
                    have.add(n.toLowerCase(Locale.ROOT));
                }
            }
        }
        String[][] wanted = {
                {"folder_path_hash_uq", "create unique index folder_path_hash_uq on " + table + " (path_hash)"},
                {"folder_path_idx", "create index folder_path_idx on " + table + " (path)"},
                {"folder_parent_idx", "create index folder_parent_idx on " + table + " (parent_folder_id)"}};
        int made = 0;
        for (String[] w : wanted) {
            if (!have.contains(w[0])) {
                try (Statement st = c.createStatement()) {
                    st.execute(w[1]);
                }
                made++;
            }
        }
        return made;
    }

    // ---- reading

    private static List<Row> readFolders(Connection c) throws SQLException {
        List<Row> rows = new ArrayList<>();
        String sql = "select f.system_id, f.name, f.isRootLevel, f.parent_folder_id, f.path, v.owningContainer "
                + "from Folder f join versionable_object v on v.system_id = f.system_id where v.nextVersion is null order by f.system_id";
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                long owning = rs.getLong(6);
                Long owningId = rs.wasNull() ? null : owning;
                long parent = rs.getLong(4);
                Long parentId = rs.wasNull() ? null : parent;
                rows.add(new Row(rs.getLong(1), rs.getString(2), rs.getBoolean(3), parentId, rs.getString(5), owningId));
            }
        }
        return rows;
    }

    /** folder id -> lowest id of a folder it is linked into (4.3.0 nesting). */
    private static Map<Long, Long> readLinks(Connection c) throws SQLException {
        Map<Long, Long> m = new HashMap<>();
        String sql = "select l.system_id, min(l.container_id) from versionableobject_container l "
                + "join Folder child on child.system_id = l.system_id join Folder par on par.system_id = l.container_id "
                + "where l.container_id <> l.system_id group by l.system_id";
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                m.put(rs.getLong(1), rs.getLong(2));
            }
        }
        return m;
    }

    // ---- planning

    private Map<Long, Plan> plan(List<Row> rows, List<Row> pendingRows, Map<Long, Long> linkParent, List<String[]> log) {
        Map<Long, Row> byId = new HashMap<>();
        rows.forEach(r -> byId.put(r.id(), r));
        Map<Long, String> pathOf = new HashMap<>();      // folders that have a path (done or newly planned)
        Map<Long, Set<String>> used = new HashMap<>();   // parent id (0: cabinets, LegacyMarker) -> lower-cased names taken
        for (Row r : rows) {
            if (r.path() != null) {
                pathOf.put(r.id(), r.path());
                used.computeIfAbsent(r.parent() == null ? 0L : r.parent(), k -> new HashSet<>()).add(r.name().toLowerCase(Locale.ROOT));
            }
        }
        // an existing cabinet (done or about to become one) called Legacy takes the orphans
        Long legacy = null;
        for (Row r : rows) {
            if (r.parent() == null && r.root() && LegacyName.equalsIgnoreCase(r.name()) && legacy == null) {
                legacy = r.id();
            }
        }
        Map<Long, Plan> plans = new TreeMap<>();
        for (Row r : pendingRows) {
            Plan p = new Plan(r);
            if (r.parent() != null) {
                p.parent = r.parent();
            } else if (r.root()) {
                p.parent = null;
            } else if (linkParent.containsKey(r.id())) {
                p.parent = linkParent.get(r.id());
                p.fromLink = true;
            } else if (r.owning() != null && !r.owning().equals(r.id()) && byId.containsKey(r.owning())) {
                p.parent = r.owning();
            } else {
                p.parent = LegacyMarker;
            }
            plans.put(r.id(), p);
        }
        Set<Long> legacyForced = new HashSet<>();
        boolean progress = true;
        while (!plans.values().stream().allMatch(p -> p.path != null)) {
            progress = false;
            for (Plan p : plans.values()) {
                if (p.path != null) {
                    continue;
                }
                String parentPath;
                Long key;
                if (p.parent == null) {
                    parentPath = "";
                    key = 0L;
                } else if (p.parent == LegacyMarker) {
                    if (legacy != null && legacy != p.id) {
                        if (!pathOf.containsKey(legacy)) {
                            continue;   // the Legacy cabinet is itself pending: wait for it
                        }
                        parentPath = pathOf.get(legacy);
                        key = legacy;
                    } else {
                        parentPath = "/" + LegacyName;
                        key = LegacyMarker;
                    }
                } else if (pathOf.containsKey(p.parent)) {
                    parentPath = pathOf.get(p.parent);
                    key = p.parent;
                } else {
                    continue;   // the parent has no path yet
                }
                String name = uniqueName(used.computeIfAbsent(key, k -> new HashSet<>()), p.name);
                if (!name.equals(p.name)) {
                    log.add(new String[]{String.valueOf(p.id), p.originalName, FolderMigrationLog.Renamed, p.name + " -> " + name + " (a sibling has the name)"});
                    p.name = name;
                }
                String path = parentPath + "/" + name;
                if (path.length() > Folder.MaxPathLength && p.parent != LegacyMarker) {
                    log.add(new String[]{String.valueOf(p.id), p.name, FolderMigrationLog.TooLong, "path of " + path.length() + " characters, moved under " + LegacyName});
                    used.get(key).remove(name.toLowerCase(Locale.ROOT));
                    p.parent = LegacyMarker;
                    p.fromLink = false;
                    progress = true;
                    continue;
                }
                p.path = path;
                pathOf.put(p.id, path);
                progress = true;
            }
            if (!progress) {
                // what is left loops or hangs from a parent that cannot be placed: the lowest id goes under Legacy
                Plan stuck = plans.values().stream().filter(p -> p.path == null).findFirst().orElseThrow();
                log.add(new String[]{String.valueOf(stuck.id), stuck.name, FolderMigrationLog.Cycle, "its parents loop or cannot be placed, moved under " + LegacyName});
                stuck.parent = LegacyMarker;
                stuck.fromLink = false;
                legacyForced.add(stuck.id);
            }
        }
        for (Plan p : plans.values()) {
            String detail = p.path;
            if (p.parent == null) {
                log.add(new String[]{String.valueOf(p.id), p.name, FolderMigrationLog.Cabinet, detail});
            } else if (p.parent == LegacyMarker) {
                log.add(new String[]{String.valueOf(p.id), p.name, FolderMigrationLog.Legacy, detail});
            } else {
                log.add(new String[]{String.valueOf(p.id), p.name, FolderMigrationLog.Nested,
                        detail + (p.fromLink ? " (was linked into its parent)" : "")});
            }
        }
        return plans;
    }

    private static String uniqueName(Set<String> used, String name) {
        String candidate = name;
        for (int n = 2; used.contains(candidate.toLowerCase(Locale.ROOT)); n++) {
            String suffix = " (" + n + ")";
            candidate = (name.length() + suffix.length() > Folder.MaxNameLength
                    ? name.substring(0, Folder.MaxNameLength - suffix.length()) : name) + suffix;
        }
        used.add(candidate.toLowerCase(Locale.ROOT));
        return candidate;
    }

    /** The id of the Legacy cabinet, made when some folder needs it and there is none. 0 when not needed. */
    private long legacyCabinet(DMSSession s, List<Row> rows, Map<Long, Plan> plans) {
        if (plans.values().stream().noneMatch(p -> p.parent != null && p.parent == LegacyMarker)) {
            return 0;
        }
        for (Row r : rows) {
            if (r.parent() == null && r.root() && LegacyName.equalsIgnoreCase(r.name())) {
                return r.id();
            }
        }
        Folder f = FolderService.createFolder(s, null, LegacyName);
        s.flushSupport();
        return f.getId();
    }

    // ---- applying

    private Result apply(DMSSession s, List<Row> rows, Map<Long, Plan> plans, long legacyId, List<String[]> log, boolean widened, int indexes) {
        int[] counts = new int[4];
        s.doJdbcWork(c -> {
            try (PreparedStatement upd = c.prepareStatement(
                    "update Folder set parent_folder_id = ?, path = ?, path_hash = ?, name = ?, isRootLevel = ? where system_id = ?");
                 PreparedStatement own = c.prepareStatement("update versionable_object set owningContainer = ? where system_id = ?");
                 PreparedStatement hasLink = c.prepareStatement("select count(*) from versionableobject_container where system_id = ? and container_id = ?");
                 PreparedStatement link = c.prepareStatement("insert into versionableobject_container (system_id, container_id) values (?, ?)");
                 PreparedStatement ins = c.prepareStatement(
                         "insert into folder_migration_log (run_time, folder_id, folder_name, action, detail) values (?, ?, ?, ?, ?)")) {
                int n = 0;
                for (Plan p : plans.values()) {
                    Long parent = p.parent == null ? null : (p.parent == LegacyMarker ? (Long) legacyId : p.parent);
                    if (parent == null) {
                        upd.setNull(1, java.sql.Types.BIGINT);
                    } else {
                        upd.setLong(1, parent);
                    }
                    upd.setString(2, p.path);
                    upd.setString(3, FolderService.hash(p.path));
                    upd.setString(4, p.name);
                    upd.setBoolean(5, parent == null);
                    upd.setLong(6, p.id);
                    upd.addBatch();
                    if (parent != null) {
                        own.setLong(1, parent);
                        own.setLong(2, p.id);
                        own.addBatch();
                        hasLink.setLong(1, p.id);
                        hasLink.setLong(2, parent);
                        try (ResultSet rs = hasLink.executeQuery()) {
                            rs.next();
                            if (rs.getLong(1) == 0) {
                                link.setLong(1, p.id);
                                link.setLong(2, parent);
                                link.addBatch();
                            }
                        }
                    }
                    if (p.parent == null) {
                        counts[0]++;
                    } else if (p.parent == LegacyMarker) {
                        counts[2]++;
                    } else {
                        counts[1]++;
                    }
                    if (!p.name.equals(p.originalName)) {
                        counts[3]++;
                    }
                    if (++n % Batch == 0) {
                        upd.executeBatch();
                        own.executeBatch();
                        link.executeBatch();
                    }
                }
                upd.executeBatch();
                own.executeBatch();
                link.executeBatch();
                Timestamp now = new Timestamp(System.currentTimeMillis());
                int k = 0;
                for (String[] l : log) {
                    ins.setTimestamp(1, now);
                    ins.setLong(2, Long.parseLong(l[0]));
                    ins.setString(3, l[1]);
                    ins.setString(4, l[2]);
                    ins.setString(5, l[3].length() > 1000 ? l[3].substring(0, 1000) : l[3]);
                    ins.addBatch();
                    if (++k % Batch == 0) {
                        ins.executeBatch();
                    }
                }
                ins.executeBatch();
                if (widened) {
                    logSchema(c, FolderMigrationLog.Widened, "Folder.name widened to " + Folder.MaxNameLength);
                }
                if (indexes > 0) {
                    logSchema(c, FolderMigrationLog.Index, indexes + " folder indexes created");
                }
            } catch (SQLException e) {
                throw new IllegalStateException("folder migration failed: " + e.getMessage(), e);
            }
            return null;
        });
        return new Result(counts[0], counts[1], counts[2], counts[3], widened, indexes);
    }

    private static void logSchema(Connection c, String action, String detail) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("insert into folder_migration_log (run_time, action, detail) values (?, ?, ?)")) {
            ps.setTimestamp(1, new Timestamp(System.currentTimeMillis()));
            ps.setString(2, action);
            ps.setString(3, detail);
            ps.executeUpdate();
        }
    }
}
