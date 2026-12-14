package com.hitorro.basedms.db;

import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.User;
import com.hitorro.basedms.auth.BaseUserAuthMethod;
import com.hitorro.basedms.auth.PasswordHasher;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DbMatrixTest;
import org.hibernate.Session;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The plaintext password migration, reversible by default: the hash step stores a hash and keeps the plaintext column
 * (so 4.0.0 still logs in after a rollback), leaves existing hashes alone, is idempotent, and leaves a row whose
 * hashing fails exactly as it was. The plaintext is erased only by the opt-in erase step. Authentication uses only the
 * hash, and nothing writes the plaintext column. H2 here, PostgreSQL and MySQL in the subclasses.
 */
class PasswordMigrationTest extends DbMatrixTest {

    private static String secret() {
        return "pw-" + UUID.randomUUID();
    }

    private final BaseUserAuthMethod auth = new BaseUserAuthMethod();
    private final java.util.Map<Long, String> names = new java.util.HashMap<>();

    /** a user row with the legacy plaintext column and the given hash, as a pre-4.1.0 database has it */
    private long legacyUser(String plaintext, String hash) {
        User u = new User();
        SecurityTestSupport.initRoot(u);
        String name = "user-" + UUID.randomUUID();
        u.setName(name);
        u.setPasswordHash(hash);
        DMSSession s = newSession();
        s.persist(u);
        s.commit();
        long id = u.getId();
        names.put(id, name);
        if (plaintext != null) {
            try (Session h = sessionFactory.openSession()) {
                h.doWork(c -> {
                    try (var ps = c.prepareStatement("update user_t set password = ? where system_id = ?")) {
                        ps.setString(1, plaintext);
                        ps.setLong(2, id);
                        ps.executeUpdate();
                    }
                });
            }
        }
        return id;
    }

    private record Row(String password, String hash) {
    }

    private Row row(long id) {
        Row[] out = new Row[1];
        try (Session h = sessionFactory.openSession()) {
            h.doWork(c -> {
                try (var ps = c.prepareStatement("select password, passwordHash from user_t where system_id = ?")) {
                    ps.setLong(1, id);
                    try (var rs = ps.executeQuery()) {
                        assertTrue(rs.next());
                        out[0] = new Row(rs.getString(1), rs.getString(2));
                    }
                }
            });
        }
        return out[0];
    }

    private boolean logsIn(long id, String password) {
        return auth.authenticate(names.get(id), password).isValid();
    }

    @Test
    void hashStepStoresAHashAndKeepsThePlaintext() {
        String pw = secret();
        long id = legacyUser(pw, null);
        PasswordMigration.Result r = new PasswordMigration().run();
        assertTrue(r.examined() >= 1 && r.hashed() >= 1);
        assertTrue(r.clean());
        Row row = row(id);
        assertEquals(pw, row.password(), "the plaintext column is kept, so a rollback to 4.0.0 still logs in");
        assertTrue(row.hash().startsWith("{bcrypt}"), row.hash());
        assertTrue(PasswordHasher.get().matches(pw, row.hash()));
    }

    @Test
    void startupWithoutTheOptInNeverErases() {
        String pw = secret();
        long id = legacyUser(pw, null);
        PasswordMigration.runAtStartup(false);
        PasswordMigration.runAtStartup(false);
        Row row = row(id);
        assertEquals(pw, row.password());
        assertTrue(PasswordHasher.get().matches(pw, row.hash()));
    }

    @Test
    void eraseIsOffByDefault() {
        String before = System.getProperty(PasswordMigration.EraseProperty);
        try {
            System.clearProperty(PasswordMigration.EraseProperty);
            org.junit.jupiter.api.Assumptions.assumeTrue(System.getenv(PasswordMigration.EraseEnv) == null);
            assertFalse(PasswordMigration.eraseRequested());
            System.setProperty(PasswordMigration.EraseProperty, "false");
            assertFalse(PasswordMigration.eraseRequested());
            System.setProperty(PasswordMigration.EraseProperty, "true");
            assertTrue(PasswordMigration.eraseRequested());
        } finally {
            if (before == null) {
                System.clearProperty(PasswordMigration.EraseProperty);
            } else {
                System.setProperty(PasswordMigration.EraseProperty, before);
            }
        }
    }

    @Test
    void optInEraseClearsPlaintextOnlyWhereAHashExists() {
        String pw = secret();
        long hashedId = legacyUser(pw, null);
        String bad = secret();
        long unhashedId = legacyUser(bad, null);
        // the hash step fails for one row: that row must keep its plaintext through the erase
        new PasswordMigration(raw -> {
            if (raw.equals(bad)) {
                throw new IllegalStateException("simulated failure");
            }
            return PasswordHasher.get().hash(raw);
        }).run();
        int cleared = new PasswordMigration().erasePlaintext();
        assertTrue(cleared >= 1);
        Row hashed = row(hashedId);
        assertNull(hashed.password(), "opted in: the plaintext is erased");
        assertTrue(PasswordHasher.get().matches(pw, hashed.hash()));
        assertTrue(logsIn(hashedId, pw), "still logs in with the hash after the erase");
        Row unhashed = row(unhashedId);
        assertEquals(bad, unhashed.password(), "a row without a hash is never erased");
        assertNull(unhashed.hash());
        // a second erase has nothing left to clear among these rows
        new PasswordMigration().erasePlaintext();
        assertEquals(bad, row(unhashedId).password());
    }

    @Test
    void startupWithTheOptInHashesThenErases() {
        String pw = secret();
        long id = legacyUser(pw, null);
        PasswordMigration.runAtStartup(true);
        Row row = row(id);
        assertNull(row.password());
        assertTrue(PasswordHasher.get().matches(pw, row.hash()));
        assertTrue(logsIn(id, pw));
    }

    @Test
    void aFourOhOhRowWithOnlyPlaintextLogsInOnceHashed() {
        String pw = secret();
        long id = legacyUser(pw, null);
        assertFalse(logsIn(id, pw), "the plaintext column is never used for authentication");
        new PasswordMigration().run();
        assertTrue(logsIn(id, pw));
        assertFalse(logsIn(id, pw + "x"));
        assertEquals(pw, row(id).password());
    }

    @Test
    void authenticationUsesTheHashNotThePlaintext() {
        String plaintext = secret();
        String current = secret();
        // the plaintext column holds an old password, the hash a newer one (a password changed on 4.1.0)
        long id = legacyUser(plaintext, PasswordHasher.get().hash(current));
        new PasswordMigration().run();
        assertTrue(logsIn(id, current));
        assertFalse(logsIn(id, plaintext), "the stale plaintext never logs in on 4.1.0");
    }

    @Test
    void hibernateNeverWritesThePlaintextColumn() {
        String pw = secret();
        long id = legacyUser(pw, null);
        new PasswordMigration().run();
        String newPw = secret();
        assertTrue(auth.changePassword(names.get(id), pw, newPw).isValid());
        Row row = row(id);
        assertEquals(pw, row.password(), "an entity update leaves the legacy column as it was");
        assertTrue(PasswordHasher.get().matches(newPw, row.hash()));
        // a user created on 4.1.0 has no plaintext at all
        User u = new User();
        SecurityTestSupport.initRoot(u);
        u.setName("user-" + UUID.randomUUID());
        u.changePassword(secret());
        DMSSession s = newSession();
        s.persist(u);
        s.commit();
        assertNull(row(u.getId()).password());
    }

    @Test
    void opaqueLegacyHashIsReplacedByAHashOfThePlaintext() {
        String pw = secret();
        long id = legacyUser(pw, "0123456789abcdef");
        new PasswordMigration().run();
        Row row = row(id);
        assertEquals(pw, row.password());
        assertTrue(PasswordHasher.get().matches(pw, row.hash()));
    }

    @Test
    void anExistingSchemeHashIsKept() {
        String real = secret();
        String existing = PasswordHasher.get().hash(real);
        String plaintext = secret();
        long id = legacyUser(plaintext, existing);
        PasswordMigration.Result r = new PasswordMigration().run();
        assertTrue(r.kept() >= 1);
        Row row = row(id);
        assertEquals(plaintext, row.password());
        assertEquals(existing, row.hash());
        assertTrue(PasswordHasher.get().matches(real, row.hash()));
    }

    @Test
    void rowsWithoutPlaintextAreUntouched() {
        String existing = PasswordHasher.get().hash(secret());
        long id = legacyUser(null, existing);
        new PasswordMigration().run();
        assertEquals(existing, row(id).hash());
        assertNull(row(id).password());
    }

    @Test
    void anEmptyPlaintextIsNotHashed() {
        long id = legacyUser("", null);
        new PasswordMigration().run();
        assertNull(row(id).hash());
        assertFalse(logsIn(id, ""));
    }

    @Test
    void aSecondRunChangesNothing() {
        long id = legacyUser(secret(), null);
        new PasswordMigration().run();
        Row first = row(id);
        new PasswordMigration().run();
        assertEquals(first, row(id), "the hash is not recomputed and the plaintext is not touched");
    }

    @Test
    void aRowWhoseHashingFailsKeepsItsPlaintextAndIsReported() {
        String bad = secret();
        String good = secret();
        long badId = legacyUser(bad, null);
        long goodId = legacyUser(good, null);
        PasswordMigration.Result r = new PasswordMigration(raw -> {
            if (raw.equals(bad)) {
                throw new IllegalStateException("simulated failure");
            }
            return PasswordHasher.get().hash(raw);
        }).run();
        assertFalse(r.clean());
        assertTrue(r.failedIds().contains(badId));
        assertFalse(r.failedIds().contains(goodId));
        Row badRow = row(badId);
        assertEquals(bad, badRow.password(), "nothing is lost for a row that could not be hashed");
        assertNull(badRow.hash());
        Row goodRow = row(goodId);
        assertEquals(good, goodRow.password());
        assertTrue(PasswordHasher.get().matches(good, goodRow.hash()));
        // the next run (with a working hasher) finishes the job
        new PasswordMigration().run();
        assertTrue(PasswordHasher.get().matches(bad, row(badId).hash()));
    }
}
