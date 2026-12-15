package com.hitorro.basedms.db;

import com.hitorro.base.objects.Containment;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.acl.AclTestBase;
import com.hitorro.basedms.folder.FolderService;
import com.hitorro.basedms.lifecycle.LifecycleSeeder;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.SystemSessions;
import com.hitorro.basedms.session.TestSessionFactory;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A database in the shape phase 3 left it (versions, labels, folders; none of the phase 4 tables and columns) is opened
 * with the phase 4 entities and Hibernate's schema update: the new tables and columns appear, nothing old changes.
 * The phase 3 shape is made from a database created by the phase 4 entities by taking the phase 4 parts away.
 */
class Phase4SchemaTest extends AclTestBase {

    /** The configuration of the database under test (not yet building). */
    protected Configuration configuration() {
        return SecurityTestSupport.configuration("jdbc:h2:mem:phase4schematest;DB_CLOSE_DELAY=-1", "sa", "");
    }

    private static String actual(Connection c, String table) throws SQLException {
        DatabaseMetaData md = c.getMetaData();
        try (ResultSet rs = md.getTables(c.getCatalog(), c.getSchema(), "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                if (rs.getString("TABLE_NAME").equalsIgnoreCase(table)) {
                    return rs.getString("TABLE_NAME");
                }
            }
        }
        return null;
    }

    private static Set<String> columns(Connection c, String table) throws SQLException {
        Set<String> out = new HashSet<>();
        try (ResultSet rs = c.getMetaData().getColumns(c.getCatalog(), c.getSchema(), actual(c, table), "%")) {
            while (rs.next()) {
                out.add(rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    private static Set<String> indexes(Connection c, String table) throws SQLException {
        Set<String> out = new HashSet<>();
        try (ResultSet rs = c.getMetaData().getIndexInfo(c.getCatalog(), c.getSchema(), actual(c, table), false, false)) {
            while (rs.next()) {
                if (rs.getString("INDEX_NAME") != null) {
                    out.add(rs.getString("INDEX_NAME").toLowerCase(Locale.ROOT));
                }
            }
        }
        return out;
    }

    /** Take the phase 4 parts out of the database. */
    private static void downgrade(Connection c) throws SQLException {
        boolean mysql = c.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT).contains("mysql");
        String vo = actual(c, "versionable_object");
        List<String> fks = new ArrayList<>();
        try (ResultSet rs = c.getMetaData().getImportedKeys(c.getCatalog(), c.getSchema(), vo)) {
            while (rs.next()) {
                String col = rs.getString("FKCOLUMN_NAME").toLowerCase(Locale.ROOT);
                if (col.equals("lifecycle_id") || col.equals("lifecycle_state_id")) {
                    fks.add(rs.getString("FK_NAME"));
                }
            }
        }
        try (Statement st = c.createStatement()) {
            for (String fk : fks) {
                st.execute("alter table " + vo + (mysql ? " drop foreign key " : " drop constraint ") + fk);
            }
            st.execute("alter table " + vo + " drop column lifecycle_id");
            st.execute("alter table " + vo + " drop column lifecycle_state_id");
            for (String t : List.of("assembly_node", "assembly", "containment", "lifecycle_state", "lifecycle")) {
                st.execute("drop table " + actual(c, t));
            }
        }
    }

    @Test
    void aPhase3DatabaseIsUpgradedByTheSchemaUpdate() throws Exception {
        // old data: a document with its CURRENT label, a folder
        DMSSession w = system();
        Document d = SecurityTestSupport.document("Old Document");
        w.persist(d);
        FolderService.mkdirs(w, "/old-folder-" + d.getGuid().substring(d.getGuid().length() - 6));
        w.commit();
        String guid = d.getGuid();
        DMSSession drop = system();
        drop.doJdbcWork(c -> {
            try {
                downgrade(c);
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
        drop.commit();
        closeAll();
        // check the phase 3 shape
        DMSSession check = system();
        check.doJdbcWork(c -> {
            try {
                assertNull(actual(c, "containment"));
                assertFalse(columns(c, "versionable_object").contains("lifecycle_id"));
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
        closeAll();

        // open it with the phase 4 entities and update the schema
        Configuration cfg = configuration();
        cfg.setProperty("hibernate.hbm2ddl.auto", "update");
        SessionFactory upgraded = cfg.buildSessionFactory();
        SessionFactory previous = TestSessionFactory.useAsDefault(upgraded);
        try {
            DMSSession s = SystemSessions.open();
            s.doJdbcWork(c -> {
                try {
                    for (String t : List.of("containment", "assembly", "assembly_node", "lifecycle", "lifecycle_state")) {
                        assertNotNull(actual(c, t), t);
                    }
                    Set<String> vo = columns(c, "versionable_object");
                    assertTrue(vo.contains("lifecycle_id") && vo.contains("lifecycle_state_id"), vo.toString());
                    assertTrue(columns(c, "containment").containsAll(Set.of("parent_id", "childcanonicalguid", "orderno", "bindinglabel",
                            "bound_version_id", "usenodelabel", "copybehavior", "nodename", "nodekey")));
                    assertTrue(columns(c, "assembly_node").containsAll(Set.of("assembly_id", "parent_node_id", "resolved_version_id", "path", "nodekey")));
                    assertTrue(indexes(c, "containment").containsAll(Set.of("containment_child_idx", "containment_bound_idx")), indexes(c, "containment").toString());
                    assertTrue(indexes(c, "assembly_node").contains("assembly_node_version_idx"));
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
                return null;
            });
            s.rollbackAndClose();
            // the old rows read as before, with no lifecycle
            DMSSession r = SystemSessions.open();
            VersionableObject old = (VersionableObject) r.getObjectFromGuid(guid);
            assertNotNull(old);
            assertNull(old.getLifecycle());
            assertNull(old.getLifecycleState());
            assertEquals("Old Document", ((Document) old).getTitle());
            r.rollbackAndClose();
            // (parent, orderNo) is unique
            DMSSession u = SystemSessions.open();
            VersionableObject parent = (VersionableObject) u.getObjectFromGuid(guid);
            assertThrows(RuntimeException.class, () -> {
                for (int i = 0; i < 2; i++) {
                    Containment c = new Containment();
                    c.setParent(parent);
                    c.setChildCanonicalGuid("x" + i);
                    c.setOrderNo(1000);
                    c.setNodeKey("k" + i);
                    u.persistSupport(c);
                    u.flushSupport();
                }
            });
            u.rollbackAndClose();
            // the seed runs on the upgraded database, once
            DMSSession seed = SystemSessions.open();
            assertTrue(LifecycleSeeder.seed(seed));
            seed.commit();
            seed.rollbackAndClose();
            DMSSession again = SystemSessions.open();
            assertFalse(LifecycleSeeder.seed(again));
            again.rollbackAndClose();
        } finally {
            TestSessionFactory.useAsDefault(previous);
            upgraded.close();
        }
    }
}
