package com.hitorro.basedms.auth;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PasswordHasherTest {
    private final PasswordHasher prod = new PasswordHasher(PasswordHasher.DefaultCost);
    private final PasswordHasher cheap = new PasswordHasher(4);

    private static String secret() {
        return "pw-" + UUID.randomUUID();
    }

    @Test
    void defaultCostIsTwelve() {
        assertEquals(12, PasswordHasher.DefaultCost);
    }

    @Test
    void hashRecordsTheSchemeAndFitsTheColumn() {
        String h = prod.hash(secret());
        assertTrue(h.startsWith("{bcrypt}$2a$12$"), h);
        assertTrue(h.length() <= PasswordHasher.MaxHashLength, "length " + h.length());
        assertTrue(PasswordHasher.isPrefixed(h));
    }

    @Test
    void matchesIsTrueOnlyForThePassword() {
        String pw = secret();
        String h = cheap.hash(pw);
        assertTrue(cheap.matches(pw, h));
        assertFalse(cheap.matches(pw + "x", h));
        assertFalse(cheap.matches(null, h));
        assertFalse(cheap.matches(pw, null));
        assertFalse(cheap.matches(pw, ""));
    }

    @Test
    void twoHashesOfOnePasswordDiffer() {
        String pw = secret();
        assertNotEquals(cheap.hash(pw), cheap.hash(pw));
    }

    @Test
    void legacyUnprefixedSha256HashVerifiesAndNeedsRehash() {
        String pw = secret();
        String legacy = PasswordHasher.sha256Hex(pw);
        assertFalse(PasswordHasher.isPrefixed(legacy));
        assertTrue(cheap.matches(pw, legacy));
        assertFalse(cheap.matches(pw + "x", legacy));
        assertTrue(cheap.needsRehash(legacy));
        // a stored hash is not itself a password for the login path
        assertFalse(cheap.matches(legacy, legacy));
    }

    @Test
    void presentedHashIsComparedExactlyForLegacyValues() {
        assertTrue(cheap.matchesPresentedHash("abc123", "abc123"));
        assertFalse(cheap.matchesPresentedHash("abc124", "abc123"));
        String stored = cheap.hash("abc123");
        assertTrue(cheap.matchesPresentedHash("abc123", stored));
        assertFalse(cheap.matchesPresentedHash("abc124", stored));
    }

    @Test
    void needsRehashForLowCostAndUnknownSchemes() {
        String low = cheap.hash(secret());
        assertTrue(prod.needsRehash(low));
        assertFalse(cheap.needsRehash(low));
        assertFalse(prod.needsRehash(prod.hash(secret())));
        assertTrue(prod.needsRehash("{md5}whatever"));
        assertTrue(prod.needsRehash(null));
    }

    @Test
    void unknownSchemeNeverMatchesAndDoesNotThrow() {
        assertFalse(cheap.matches(secret(), "{nope}abc"));
        assertFalse(cheap.matches(secret(), "{bcrypt}notahash"));
    }
}
