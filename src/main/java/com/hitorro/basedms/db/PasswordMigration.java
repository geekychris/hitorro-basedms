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
 * Moves the legacy plaintext {@code user_t.password} column into {@code passwordHash} and empties it.
 * <p/>
 * For every row with a non-null password: if {@code passwordHash} is null or not a {@code {scheme}hash}, it is set to
 * a bcrypt hash of the password; the password is then set to NULL. Each row is its own transaction. A row whose hashing
 * fails is left untouched (its plaintext stays, so nothing is lost) and counted as failed. The run is idempotent, and
 * logs counts and row ids only, never a value.
 * <p/>
 * <b>The migration cannot be undone.</b> Back the database up before the first run. It can be switched off with
 * the system property {@code hitorro.dms.migrate-passwords=false}.
 */
public class PasswordMigration {
    public static final String EnabledProperty = "hitorro.dms.migrate-passwords";

    private final Function<String, String> hasher;

    public PasswordMigration() {
        this(raw -> PasswordHasher.get().hash(raw));
    }

    /** For tests: supply the hashing function. */
    public PasswordMigration(Function<String, String> hasher) {
        this.hasher = hasher;
    }

    public static boolean isEnabled() {
        return !"false".equalsIgnoreCase(System.getProperty(EnabledProperty, "true"));
    }

    /**
     * Result counts of a run.
     *
     * @param examined rows that still had a plaintext password
     * @param hashed   rows whose plaintext was hashed into passwordHash
     * @param kept     rows that already had a {scheme} hash, so only the plaintext was nulled
     * @param failed   rows left untouched because hashing or the update failed
     * @param failedIds ids of the failed rows
     */
    public record Result(int examined, int hashed, int kept, int failed, List<Long> failedIds) {
        public boolean clean() {
            return failed == 0;
        }
    }

    private record Row(long id, String password, String hash) {
    }

    public Result run() {
        List<Row> rows = new ArrayList<>();
        DMSSession read = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSession();
        try {
            read.doJdbcWork(c -> {
                rows.addAll(readRows(c));
                return null;
            });
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(read);
        }
        int hashed = 0, kept = 0;
        List<Long> failed = new ArrayList<>();
        for (Row row : rows) {
            boolean keepHash = PasswordHasher.isPrefixed(row.hash());
            String newHash = null;
            if (!keepHash) {
                try {
                    newHash = hasher.apply(row.password());
                } catch (RuntimeException e) {
                    failed.add(row.id());
                    continue;
                }
            }
            if (updateRow(row.id(), newHash, keepHash)) {
                if (keepHash) {
                    kept++;
                } else {
                    hashed++;
                }
            } else {
                failed.add(row.id());
            }
        }
        Result r = new Result(rows.size(), hashed, kept, failed.size(), failed);
        if (r.examined() > 0 || r.failed() > 0) {
            Log.util.info("Password migration: %s rows examined, %s hashed, %s kept existing hash, %s failed",
                    r.examined(), r.hashed(), r.kept(), r.failed());
            if (r.failed() > 0) {
                Log.util.error("Password migration: %s rows were left unchanged (user_t ids %s)", r.failed(), r.failedIds());
            }
        }
        return r;
    }

    private static List<Row> readRows(Connection c) {
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "select system_id, password, passwordHash from user_t where password is not null");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new Row(rs.getLong(1), rs.getString(2), rs.getString(3)));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("password migration could not read user_t", e);
        }
        return rows;
    }

    private boolean updateRow(long id, String newHash, boolean keepHash) {
        DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSession();
        try {
            final boolean[] ok = {false};
            s.doJdbcWork(c -> {
                String sql = keepHash
                        ? "update user_t set password = null where system_id = ? and password is not null"
                        : "update user_t set password = null, passwordHash = ? where system_id = ? and password is not null";
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    if (keepHash) {
                        ps.setLong(1, id);
                    } else {
                        ps.setString(1, newHash);
                        ps.setLong(2, id);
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
