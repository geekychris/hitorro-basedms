package com.hitorro.basedms.db;

import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.User;
import com.hitorro.basedms.auth.PasswordHasher;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DbMatrixTest;
import org.hibernate.Session;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The plaintext password migration: hashes into passwordHash, nulls the column, leaves existing hashes alone, is
 * idempotent, and leaves a row whose hashing fails exactly as it was. H2 here, PostgreSQL and MySQL in the subclasses.
 */
class PasswordMigrationTest extends DbMatrixTest {

    private static String secret() {
        return "pw-" + UUID.randomUUID();
    }

    /** a user row with the legacy plaintext column and the given hash, as a pre-4.1.0 database has it */
    private long legacyUser(String plaintext, String hash) {
        User u = new User();
        SecurityTestSupport.initRoot(u);
        u.setName("user-" + UUID.randomUUID());
        u.setPasswordHash(hash);
        DMSSession s = newSession();
        s.persist(u);
        s.commit();
        long id = u.getId();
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

    @Test
    void plaintextIsHashedAndTheColumnEmptied() {
        String pw = secret();
        long id = legacyUser(pw, null);
        PasswordMigration.Result r = new PasswordMigration().run();
        assertTrue(r.examined() >= 1 && r.hashed() >= 1);
        assertTrue(r.clean());
        Row row = row(id);
        assertNull(row.password());
        assertTrue(row.hash().startsWith("{bcrypt}"), row.hash());
        assertTrue(PasswordHasher.get().matches(pw, row.hash()));
    }

    @Test
    void opaqueLegacyHashIsReplacedByAHashOfThePlaintext() {
        String pw = secret();
        long id = legacyUser(pw, "0123456789abcdef");
        new PasswordMigration().run();
        Row row = row(id);
        assertNull(row.password());
        assertTrue(PasswordHasher.get().matches(pw, row.hash()));
    }

    @Test
    void anExistingSchemeHashIsKeptAndOnlyThePlaintextIsRemoved() {
        String real = secret();
        String existing = PasswordHasher.get().hash(real);
        long id = legacyUser(secret(), existing);
        PasswordMigration.Result r = new PasswordMigration().run();
        assertTrue(r.kept() >= 1);
        Row row = row(id);
        assertNull(row.password());
        assertEquals(existing, row.hash());
        assertTrue(PasswordHasher.get().matches(real, row.hash()));
    }

    @Test
    void rowsWithoutPlaintextAreUntouched() {
        String existing = PasswordHasher.get().hash(secret());
        long id = legacyUser(null, existing);
        new PasswordMigration().run();
        assertEquals(existing, row(id).hash());
    }

    @Test
    void aSecondRunChangesNothing() {
        long id = legacyUser(secret(), null);
        new PasswordMigration().run();
        Row first = row(id);
        PasswordMigration.Result again = new PasswordMigration().run();
        assertEquals(0, again.examined());
        assertEquals(first, row(id));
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
        assertNull(goodRow.password());
        assertTrue(PasswordHasher.get().matches(good, goodRow.hash()));
        // the next run (with a working hasher) finishes the job
        assertTrue(new PasswordMigration().run().clean());
        assertNull(row(badId).password());
    }
}
