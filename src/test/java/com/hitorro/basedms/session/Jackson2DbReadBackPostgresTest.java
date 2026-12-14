package com.hitorro.basedms.session;

import org.testcontainers.containers.JdbcDatabaseContainer;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Map;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Jackson2DbReadBackTest on Postgres (TestDatabases.postgres()) in a container; skipped without Docker. */
@Testcontainers(disabledWithoutDocker = true)
class Jackson2DbReadBackPostgresTest extends Jackson2DbReadBackTest {

    @Container
    static final JdbcDatabaseContainer<?> DB = TestDatabases.postgres();

    @Override
    protected String db() {
        return "postgres";
    }

    @Override
    protected String url() {
        return DB.getJdbcUrl();
    }

    @Override
    protected String user() {
        return DB.getUsername();
    }

    @Override
    protected String password() {
        return DB.getPassword();
    }

    /** The written large objects start at the first id PostgreSQL handed out, not at the golden file's. */
    @Override
    protected long largeObjectShift(Connection c, Map<String, String> goldenRows) throws Exception {
        long golden = firstGoldenLargeObject(goldenRows);
        if (golden < 0) {
            return 0;
        }
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("select min(oid) from pg_largeobject_metadata")) {
            rs.next();
            long first = rs.getLong(1);
            return rs.wasNull() ? 0 : first - golden;
        }
    }
}
