package com.hitorro.basedms.session;

import com.hitorro.basedms.session.PostgresTestDatabase.Mode;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PostgresTestDatabaseTest {

    @Test
    void toJdbc() {
        String pw = "x" + java.util.UUID.randomUUID() + "@:/";
        String enc = java.net.URLEncoder.encode(pw, java.nio.charset.StandardCharsets.UTF_8);
        var j = PostgresTestDatabase.toJdbc("postgres://cloudws:" + enc + "@127.0.0.1:5433/test?sslmode=disable");
        assertEquals("jdbc:postgresql://127.0.0.1:5433/test?sslmode=disable", j.url());
        assertEquals("cloudws", j.user());
        assertEquals(pw, j.password());
        assertEquals("jdbc:postgresql://h:5432/d", PostgresTestDatabase.toJdbc("postgresql://u@h/d").url());
        assertThrows(IllegalArgumentException.class, () -> PostgresTestDatabase.toJdbc("mysql://u@h/d"));
    }

    @Test
    void modeSelection() {
        String u = "postgres://u@h/d";
        assertEquals(Mode.URL, PostgresTestDatabase.select(Map.of("TEST_DATABASE_URL", u), false));
        assertEquals(Mode.URL, PostgresTestDatabase.select(Map.of("DATABASE_URL_TEST", u), true));
        assertEquals(Mode.CONTAINER, PostgresTestDatabase.select(Map.of(), true));
        assertEquals(Mode.DISABLED, PostgresTestDatabase.select(Map.of(), false));
        assertEquals(Mode.MISSING, PostgresTestDatabase.select(Map.of("REQUIRE_TEST_DATABASE", "1"), false));
        assertEquals(Mode.URL, PostgresTestDatabase.select(
                Map.of("TEST_DATABASE_URL", u, "REQUIRE_TEST_DATABASE", "1"), false));
    }

    @Test
    void freshDatabasePerClass() throws Exception {
        String url = System.getenv("TEST_DATABASE_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "TEST_DATABASE_URL not set");
        var a = new PostgresTestDatabase(System.getenv(), false);
        var b = new PostgresTestDatabase(System.getenv(), false);
        a.beforeAll(null);
        b.beforeAll(null);
        try {
            assertNotEquals(a.getJdbcUrl(), b.getJdbcUrl());
            for (var d : new PostgresTestDatabase[] {a, b}) {
                try (Connection c = DriverManager.getConnection(d.getJdbcUrl(), d.getUsername(), d.getPassword());
                     ResultSet rs = c.createStatement().executeQuery("select 1")) {
                    assertTrue(rs.next());
                }
            }
        } finally {
            a.afterAll(null);
            b.afterAll(null);
        }
        assertThrows(java.sql.SQLException.class,
                () -> DriverManager.getConnection(a.getJdbcUrl(), a.getUsername(), a.getPassword()));
    }
}
