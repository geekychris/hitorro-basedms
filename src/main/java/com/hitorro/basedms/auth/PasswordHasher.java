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
package com.hitorro.basedms.auth;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

/**
 * Password hashing for {@code User.passwordHash}. Hashes are written as {@code {id}hash}, so the scheme is recorded
 * in the stored string and another scheme (argon2, say) can be added without a migration. New hashes are
 * {@code {bcrypt}} at cost 12 (68 characters, which fits the 80 character column).
 * <p/>
 * A value with no {@code {id}} prefix is a <em>legacy</em> hash. It is verified as a lowercase hex SHA-256 digest of
 * the password (or, for command clients that send a pre-computed hash, by exact match), and should be re-hashed with
 * {@link #hash(String)} after a successful check ({@link #needsRehash(String)}).
 */
public final class PasswordHasher {
    public static final String BcryptId = "bcrypt";
    public static final String CostProperty = "hitorro.dms.bcrypt.cost";
    public static final int DefaultCost = 12;
    /** Largest hash that fits the passwordHash column. */
    public static final int MaxHashLength = 80;

    private static final PasswordHasher INSTANCE = new PasswordHasher(costFromSystem());

    private final int cost;
    private final PasswordEncoder encoder;

    public PasswordHasher(int cost) {
        this.cost = cost;
        Map<String, PasswordEncoder> encoders = new HashMap<>();
        encoders.put(BcryptId, new BCryptPasswordEncoder(cost));
        this.encoder = new DelegatingPasswordEncoder(BcryptId, encoders);
    }

    public static PasswordHasher get() {
        return INSTANCE;
    }

    private static int costFromSystem() {
        String c = System.getProperty(CostProperty);
        if (c != null) {
            try {
                int v = Integer.parseInt(c.trim());
                if (v >= 4 && v <= 31) {
                    return v;
                }
            } catch (NumberFormatException ignored) {
                // fall through to the default
            }
        }
        return DefaultCost;
    }

    /**
     * Hash a password for storage.
     */
    public String hash(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("password is null");
        }
        String h = encoder.encode(raw);
        if (h.length() > MaxHashLength) {
            throw new IllegalStateException("hash does not fit the passwordHash column");
        }
        return h;
    }

    /**
     * Check a password against a stored value, in constant time for the legacy case.
     */
    public boolean matches(String raw, String stored) {
        if (raw == null || stored == null || stored.isEmpty()) {
            return false;
        }
        if (isPrefixed(stored)) {
            try {
                return encoder.matches(raw, stored);
            } catch (RuntimeException e) {
                return false;
            }
        }
        return constantTimeEquals(stored, sha256Hex(raw));
    }

    /**
     * For clients that send a pre-computed hash (UserManagerCommand): a prefixed stored value is verified as a
     * password, an unprefixed one must equal the presented value exactly.
     */
    public boolean matchesPresentedHash(String presented, String stored) {
        if (presented == null || stored == null || stored.isEmpty()) {
            return false;
        }
        if (isPrefixed(stored)) {
            return matches(presented, stored);
        }
        return constantTimeEquals(stored, presented);
    }

    /**
     * True if the stored value should be replaced by a fresh hash after a successful login: a legacy value, an
     * unknown scheme, or a bcrypt hash with a lower cost than now.
     */
    public boolean needsRehash(String stored) {
        if (stored == null || !isPrefixed(stored)) {
            return true;
        }
        if (!stored.startsWith("{" + BcryptId + "}")) {
            return true;
        }
        String body = stored.substring(BcryptId.length() + 2);
        // $2a$12$....
        if (body.length() < 7 || body.charAt(0) != '$') {
            return true;
        }
        try {
            int storedCost = Integer.parseInt(body.substring(4, 6));
            return storedCost < cost;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    /**
     * True if the value looks like {@code {scheme}hash}.
     */
    public static boolean isPrefixed(String stored) {
        if (stored == null || stored.length() < 3 || stored.charAt(0) != '{') {
            return false;
        }
        int close = stored.indexOf('}');
        return close > 1 && close < stored.length() - 1;
    }

    /** The legacy digest, for tests that need a legacy value. */
    public static String sha256HexForTest(String s) {
        return sha256Hex(s);
    }

    static String sha256Hex(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder(d.length * 2);
            for (byte x : d) {
                b.append(Character.forDigit((x >> 4) & 0xF, 16)).append(Character.forDigit(x & 0xF, 16));
            }
            return b.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
