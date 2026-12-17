package com.hitorro.basedms.folder;

import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.PostgresTestDatabase;
import com.hitorro.basedms.session.TestDatabases;
import com.hitorro.basedms.session.TestSessionFactory;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HITORRO-99: listing a folder must not plan a polymorphic VersionableObject query that joins every subclass table.
 * On freshly created, never analyzed tables that query is estimated at hundreds of millions of rows, above
 * jit_above_cost (100000), and Postgres JIT-compiles it (4.3 s for 7 objects).
 */
class FolderListingJitPostgresTest extends FolderTestBase {
    @RegisterExtension
    static final PostgresTestDatabase DB = TestDatabases.postgres();

    static final List<String> SQL = new CopyOnWriteArrayList<>();

    public static class Capture implements StatementInspector {
        @Override
        public String inspect(String sql) {
            SQL.add(sql);
            return sql;
        }
    }

    @Override
    protected SessionFactory openDatabase() {
        Configuration cfg = TestSessionFactory.configuration(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword(),
                SecurityTestSupport.allEntities());
        cfg.setProperty("hibernate.session_factory.statement_inspector", Capture.class.getName());
        return cfg.buildSessionFactory();
    }

    @Test
    void folderListingSqlStaysBelowJitCostAndDoesNotJoinEverySubclass() throws Exception {
        String guid = mkdirs(p("/Big"));
        for (int i = 0; i < 10; i++) {
            docIn(p("/Big"), "doc" + i);
        }
        DMSSession s = system();
        Folder f = (Folder) s.getObjectFromGuid(guid);
        SQL.clear();
        FolderService.listChildren(s, f, 0, 200);
        List<String> listing = SQL.stream().filter(q -> q.toLowerCase().startsWith("select")
                && q.toLowerCase().contains("versionable_object")).toList();
        assertFalse(listing.isEmpty(), "the listing's object query was not captured: " + SQL);
        long id = f.getId();
        s.rollbackAndClose();

        try (Connection c = DriverManagerHolder.connect(DB); Statement st = c.createStatement()) {
            for (String q : listing) {
                int joins = q.toLowerCase().split("\\bjoin\\b", -1).length - 1;
                assertTrue(joins <= 4, "folder listing joins " + joins + " tables, not just what the DTOs need: " + q);
                String literal = q.replace("?", Long.toString(id)); // every parameter (folder id, page ids) as a number
                try (ResultSet rs = st.executeQuery("explain (format json) " + literal)) {
                    rs.next();
                    Matcher m = Pattern.compile("\"Total Cost\":\\s*([0-9.eE+]+)").matcher(rs.getString(1));
                    assertTrue(m.find());
                    double cost = Double.parseDouble(m.group(1));
                    assertTrue(cost < 100000, "planner cost " + cost + " is above jit_above_cost (100000), Postgres would JIT it");
                }
            }
        }
    }

    /** Plain JDBC connection to the test database. */
    static final class DriverManagerHolder {
        static Connection connect(PostgresTestDatabase db) throws Exception {
            return java.sql.DriverManager.getConnection(db.getJdbcUrl(), db.getUsername(), db.getPassword());
        }
    }
}
