package com.hitorro.basedms.session;

import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.JdbcDatabaseContainer;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;

/**
 * The PostgreSQL of a test class, as a JUnit extension ({@code @RegisterExtension static final}).
 * <ul>
 *   <li>{@code TEST_DATABASE_URL} (or {@code DATABASE_URL_TEST}) set: use that server, with a fresh
 *       database per test class (created before, dropped after). The cloud-stack {@code postgres}
 *       capability exports it; no Docker needed. When it is set the tests never skip.</li>
 *   <li>unset, Docker available: a PostgreSQL Testcontainer, as before.</li>
 *   <li>neither: the class is skipped, or fails when {@code REQUIRE_TEST_DATABASE} is 1/true.</li>
 * </ul>
 */
public final class PostgresTestDatabase implements BeforeAllCallback, AfterAllCallback, ExecutionCondition {

    public enum Mode { URL, CONTAINER, DISABLED, MISSING }

    /** A JDBC connection target. */
    public record Jdbc(String url, String user, String password) {
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Map<String, String> env;
    private final boolean dockerAvailable;
    private Mode mode;
    private Jdbc server;     // URL mode: the server URL as given
    private Jdbc jdbc;       // what the tests connect to
    private String created;  // database (or schema) created for this class
    private boolean schemaFallback;
    private JdbcDatabaseContainer<?> container;

    public PostgresTestDatabase() {
        this(System.getenv(), null);
    }

    /** For tests of the selection logic; dockerAvailable null probes Docker lazily. */
    PostgresTestDatabase(Map<String, String> env, Boolean dockerAvailable) {
        this.env = env;
        this.dockerAvailable = dockerAvailable != null ? dockerAvailable : probeDocker();
        this.mode = select(env, this.dockerAvailable);
    }

    private static boolean probeDocker() {
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    static String urlFrom(Map<String, String> env) {
        for (String k : new String[] {"TEST_DATABASE_URL", "DATABASE_URL_TEST"}) {
            String v = env.get(k);
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    static Mode select(Map<String, String> env, boolean docker) {
        if (urlFrom(env) != null) {
            return Mode.URL;
        }
        if (docker) {
            return Mode.CONTAINER;
        }
        String req = env.get("REQUIRE_TEST_DATABASE");
        boolean required = req != null && (req.equals("1") || req.equalsIgnoreCase("true"));
        return required ? Mode.MISSING : Mode.DISABLED;
    }

    public Mode mode() {
        return mode;
    }

    /** postgres://user:pw@host:port/db?sslmode=disable becomes jdbc:postgresql://host:port/db?sslmode=disable. */
    public static Jdbc toJdbc(String url) {
        URI u = URI.create(url);
        String scheme = u.getScheme();
        if (!"postgres".equals(scheme) && !"postgresql".equals(scheme)) {
            throw new IllegalArgumentException("not a postgres:// URL: " + scheme);
        }
        String user = "";
        String password = "";
        String info = u.getRawUserInfo();
        if (info != null) {
            int c = info.indexOf(':');
            user = decode(c < 0 ? info : info.substring(0, c));
            password = c < 0 ? "" : decode(info.substring(c + 1));
        }
        int port = u.getPort() < 0 ? 5432 : u.getPort();
        String path = u.getRawPath() == null ? "" : u.getRawPath();
        String query = u.getRawQuery() == null ? "" : "?" + u.getRawQuery();
        return new Jdbc("jdbc:postgresql://" + u.getHost() + ":" + port + path + query, user, password);
    }

    private static String decode(String s) {
        return URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8);
    }

    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext ctx) {
        if (mode == Mode.DISABLED) {
            return ConditionEvaluationResult.disabled(
                    "no PostgreSQL: set TEST_DATABASE_URL or start Docker (REQUIRE_TEST_DATABASE=1 to fail instead)");
        }
        return ConditionEvaluationResult.enabled(mode.name());
    }

    @Override
    public void beforeAll(ExtensionContext ctx) throws Exception {
        switch (mode) {
            case MISSING -> throw new IllegalStateException(
                    "REQUIRE_TEST_DATABASE is set but neither TEST_DATABASE_URL nor Docker is available");
            case URL -> {
                server = toJdbc(urlFrom(env));
                createDatabase();
            }
            case CONTAINER -> {
                container = TestDatabases.postgresContainer();
                container.start();
                jdbc = new Jdbc(container.getJdbcUrl(), container.getUsername(), container.getPassword());
            }
            default -> { }
        }
    }

    private void createDatabase() throws SQLException {
        String name = "t_" + Long.toHexString(RANDOM.nextLong() & Long.MAX_VALUE);
        try (Connection c = DriverManager.getConnection(server.url(), server.user(), server.password());
             Statement s = c.createStatement()) {
            try {
                s.execute("CREATE DATABASE " + name);
                created = name;
                jdbc = new Jdbc(withDatabase(server.url(), name), server.user(), server.password());
                return;
            } catch (SQLException denied) {
                // no CREATEDB privilege: isolate with a schema instead
                s.execute("CREATE SCHEMA " + name);
                created = name;
                schemaFallback = true;
                String sep = server.url().contains("?") ? "&" : "?";
                jdbc = new Jdbc(server.url() + sep + "currentSchema=" + name, server.user(), server.password());
            }
        }
    }

    private static String withDatabase(String url, String db) {
        int q = url.indexOf('?');
        String base = q < 0 ? url : url.substring(0, q);
        String query = q < 0 ? "" : url.substring(q);
        return base.substring(0, base.lastIndexOf('/') + 1) + db + query;
    }

    @Override
    public void afterAll(ExtensionContext ctx) throws Exception {
        if (container != null) {
            container.stop();
            container = null;
        }
        if (created != null) {
            try (Connection c = DriverManager.getConnection(server.url(), server.user(), server.password());
                 Statement s = c.createStatement()) {
                s.execute(schemaFallback
                        ? "DROP SCHEMA " + created + " CASCADE"
                        : "DROP DATABASE IF EXISTS " + created + " WITH (FORCE)");
            } finally {
                created = null;
            }
        }
    }

    public String getJdbcUrl() {
        return jdbc.url();
    }

    public String getUsername() {
        return jdbc.user();
    }

    public String getPassword() {
        return jdbc.password();
    }
}
