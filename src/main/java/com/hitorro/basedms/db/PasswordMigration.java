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

import com.hitorro.basedms.auth.PasswordHasher;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DMSSessionFactory;
import com.hitorro.util.core.Log;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Hashes the legacy plaintext {@code user_t.password} column into {@code passwordHash}. <b>Reversible by default.</b>
 * <p/>
 * <b>Hash step</b> ({@link #run()}, at every start unless {@code hitorro.dms.migrate-passwords=false}): for every row
 * with a non-empty plaintext password whose {@code passwordHash} is null, empty or not a {@code {scheme}hash}, it
 * stores a bcrypt hash of the plaintext in {@code passwordHash}. The plaintext column is <i>not</i> touched, so
 * basedms 4.0.0 (which logs in against the plaintext) still works after a rollback. A row that already has a
 * {@code {scheme}} hash is left alone. Each row is its own compare-and-set update, so a row that changed in between
 * is skipped. A row whose hashing fails is left untouched and counted as failed; the next start retries it.
 * <p/>
 * <b>Erase step</b> ({@link #erasePlaintext()}): opt-in only, when {@code dms.security.erasePlaintextPasswords=true}
 * (system property) or {@code DMS_SECURITY_ERASE_PLAINTEXT_PASSWORDS=true} (environment). It nulls the plaintext of
 * every row that has a {@code {scheme}} hash (never of a row without one, so nobody is locked out) and logs how many
 * rows it cleared. <b>This cannot be undone</b>: after it, a rollback to 4.0.0 no longer logs those users in. Back
 * the database up first.
 * <p/>
 * Logs counts and row ids only, never a value. Plaintext is read here only to hash it; nothing in basedms 4.1.0
 * reads it for authentication or writes it.
 */
public class PasswordMigration {
    /** System property: {@code false} switches the automatic hash step at startup off. */
    public static final String EnabledProperty = "hitorro.dms.migrate-passwords";
    /** System property: {@code true} opts in to erasing (nulling) the plaintext column once each row has a hash. */
    public static final String EraseProperty = "dms.security.erasePlaintextPasswords";
    /** Environment variable equivalent of {@link #EraseProperty}. */
    public static final String EraseEnv = "DMS_SECURITY_ERASE_PLAINTEXT_PASSWORDS";

    private final Function<String, String> hasher;

    public PasswordMigration() {
        this(raw -> PasswordHasher.get().hash(raw));
    }

    /** For tests: supply the hashing function. */
    public PasswordMigration(Function<String, String> hasher) {
        this.hasher = hasher;
    }

    public static boolean isEnabled() {
        return !"false".equalsIgnoreCase(System.getProperty(EnabledProperty, "true").trim());
    }

    /** True only when the operator opted in to erasing the plaintext column (default false). */
    public static boolean eraseRequested() {
        String v = System.getProperty(EraseProperty);
        if (v == null) {
            v = System.getenv(EraseEnv);
        }
        return v != null && "true".equalsIgnoreCase(v.trim());
    }

    /**
     * What a start does: the hash step (unless switched off), then the erase step if it was opted in to.
     *
     * @param erase whether to run the erase step (callers pass {@link #eraseRequested()}, or a framework setting)
     */
    public static void runAtStartup(boolean erase) {
        PasswordMigration m = new PasswordMigration();
        if (isEnabled()) {
            m.run();
        }
        if (erase) {
            m.erasePlaintext();
        }
    }

    /**
     * Result counts of a hash run.
     *
     * @param examined  rows that still had a plaintext password
     * @param hashed    rows whose plaintext was hashed into passwordHash (plaintext kept)
     * @param kept      rows that already had a {scheme} hash, left as they were
     * @param failed    rows left untouched because hashing or the update failed
     * @param failedIds ids of the failed rows
     */
    public record Result(int examined, int hashed, int kept, int failed, List<Long> failedIds) {
        public boolean clean() {
            return failed == 0;
        }
    }

    private record Row(long id, String password, String hash) {
    }

    /**
     * The hash step. Never changes the plaintext column.
     */
    public Result run() {
        List<Row> rows = readRows();
        int hashed = 0, kept = 0;
        List<Long> failed = new ArrayList<>();
        for (Row row : rows) {
            if (PasswordHasher.isPrefixed(row.hash())) {
                kept++;
                continue;
            }
            String newHash;
            try {
                newHash = hasher.apply(row.password());
            } catch (RuntimeException e) {
                failed.add(row.id());
                continue;
            }
            if (storeHash(row.id(), row.hash(), newHash)) {
                hashed++;
            } else {
                failed.add(row.id());
            }
        }
        Result r = new Result(rows.size(), hashed, kept, failed.size(), failed);
        if (r.hashed() > 0 || r.failed() > 0) {
            Log.util.info("Password migration: %s rows with a legacy plaintext password, %s hashed (plaintext kept), "
                    + "%s already hashed, %s failed", r.examined(), r.hashed(), r.kept(), r.failed());
            if (r.failed() > 0) {
                Log.util.error("Password migration: %s rows were left unchanged (user_t ids %s)", r.failed(), r.failedIds());
            }
        }
        return r;
    }

    /**
     * The erase step: nulls the plaintext of every row that has a {scheme} hash, in one transaction. Rows without a
     * usable hash keep their plaintext (and are reported), so nobody is locked out. Cannot be undone.
     *
     * @return the number of rows whose plaintext was cleared
     */
    public int erasePlaintext() {
        List<Long> erasable = new ArrayList<>();
        int unhashed = 0;
        for (Row row : readRows()) {
            if (PasswordHasher.isPrefixed(row.hash())) {
                erasable.add(row.id());
            } else {
                unhashed++;
            }
        }
        int cleared = 0;
        if (!erasable.isEmpty()) {
            DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
            try {
                final int[] n = {0};
                s.doJdbcWork(c -> {
                    try (PreparedStatement ps = c.prepareStatement(
                            "update user_t set password = null where system_id = ? and password is not null and passwordHash is not null")) {
                        for (Long id : erasable) {
                            ps.setLong(1, id);
                            n[0] += ps.executeUpdate();
                        }
                    } catch (SQLException e) {
                        throw new IllegalStateException("password migration could not erase plaintext", e);
                    }
                    return null;
                });
                s.commit();
                cleared = n[0];
            } finally {
                DMSSessionFactory.getFactory().rollbackClose(s);
            }
        }
        Log.util.info("Password migration: %s=true, erased the plaintext password of %s user_t rows; %s rows "
                + "without a hash kept theirs", EraseProperty, cleared, unhashed);
        return cleared;
    }

    private static List<Row> readRows() {
        List<Row> rows = new ArrayList<>();
        DMSSession read = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        try {
            read.doJdbcWork(c -> {
                rows.addAll(readRows(c));
                return null;
            });
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(read);
        }
        return rows;
    }

    private static List<Row> readRows(Connection c) {
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "select system_id, password, passwordHash from user_t where password is not null");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String pw = rs.getString(2);
                // an empty plaintext is not a password (4.0.0 let such a user in with an empty one): not hashed
                if (pw != null && !pw.isEmpty()) {
                    rows.add(new Row(rs.getLong(1), pw, rs.getString(3)));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("password migration could not read user_t", e);
        }
        return rows;
    }

    /** Sets passwordHash if it is still what was read (compare-and-set); the plaintext column is not touched. */
    private boolean storeHash(long id, String oldHash, String newHash) {
        DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        try {
            final boolean[] ok = {false};
            s.doJdbcWork(c -> {
                String sql = oldHash == null
                        ? "update user_t set passwordHash = ? where system_id = ? and passwordHash is null"
                        : "update user_t set passwordHash = ? where system_id = ? and passwordHash = ?";
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, newHash);
                    ps.setLong(2, id);
                    if (oldHash != null) {
                        ps.setString(3, oldHash);
                    }
                    ok[0] = ps.executeUpdate() == 1;
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
                return null;
            });
            if (ok[0]) {
                s.commit();
            }
            return ok[0];
        } catch (RuntimeException e) {
            return false;
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(s);
        }
    }
}
