package com.hitorro.base.objects;

import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DbMatrixTest;
import org.hibernate.Session;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** API tokens: only the SHA-256 is stored, and lookup is by that hash with a bound parameter. */
class ApiTokenTest extends DbMatrixTest {

    private User user() {
        User u = new User();
        SecurityTestSupport.initRoot(u);
        u.setName("tok-" + UUID.randomUUID());
        DMSSession s = newSession();
        s.persist(u);
        s.commit();
        return u;
    }

    @Test
    void aTokenHasThePrefixAndOnlyItsHashIsStored() {
        User u = user();
        ApiToken.Created c = ApiToken.create(u, "nightly", null);
        String raw = c.rawToken();
        assertTrue(raw.startsWith("hdms_" + c.token().getPrefix() + "_"));
        assertTrue(raw.length() >= 5 + 8 + 1 + 43);
        assertEquals(64, c.token().getTokenHash().length());
        assertEquals(ApiToken.hash(raw), c.token().getTokenHash());
        assertNotEquals(raw, c.token().getTokenHash());
        DMSSession s = newSession();
        s.persist(c.token());
        s.commit();
        try (Session h = sessionFactory.openSession()) {
            h.doWork(conn -> {
                try (var ps = conn.prepareStatement("select count(*) from api_token where tokenHash = ?")) {
                    ps.setString(1, ApiToken.hash(raw));
                    try (var rs = ps.executeQuery()) {
                        rs.next();
                        assertEquals(1, rs.getInt(1));
                    }
                }
                // the raw token is nowhere in the table
                try (var st = conn.createStatement(); var rs = st.executeQuery("select * from api_token")) {
                    int cols = rs.getMetaData().getColumnCount();
                    while (rs.next()) {
                        for (int i = 1; i <= cols; i++) {
                            Object v = rs.getObject(i);
                            assertFalse(v != null && v.toString().contains(raw));
                        }
                    }
                }
            });
        }
    }

    @Test
    void findByRawTokenAndRevocationAndExpiry() {
        User u = user();
        ApiToken.Created ok = ApiToken.create(u, "ok", null);
        ApiToken.Created expired = ApiToken.create(u, "old", new Date(System.currentTimeMillis() - 1000));
        DMSSession s = newSession();
        s.persist(ok.token());
        s.persist(expired.token());
        s.commit();

        DMSSession r = com.hitorro.basedms.session.TestSessionFactory.newSystemSession();
        ApiToken found = ApiToken.findByRawToken(r, ok.rawToken());
        assertNotNull(found);
        assertTrue(found.isActive(new Date()));
        assertEquals(u.getId(), found.getUserId());
        assertNull(ApiToken.findByRawToken(r, ok.rawToken() + "x"));
        assertNull(ApiToken.findByRawToken(r, "hdms_x' or '1'='1"));
        assertFalse(ApiToken.findByRawToken(r, expired.rawToken()).isActive(new Date()));
        found.revoke();
        r.saveOrUpdate(found);
        r.commit();
        assertFalse(ApiToken.findByRawToken(com.hitorro.basedms.session.TestSessionFactory.newSystemSession(), ok.rawToken()).isActive(new Date()));
        assertEquals(2, ApiToken.forUser(com.hitorro.basedms.session.TestSessionFactory.newSystemSession(), u.getId()).size());
        assertNotNull(ApiToken.findByPrefix(com.hitorro.basedms.session.TestSessionFactory.newSystemSession(), ok.token().getPrefix()));
    }

    @Test
    void onlyHdmsTokensLookLikeTokens() {
        assertTrue(ApiToken.looksLikeToken("hdms_abcdefgh_xxxxxxxx"));
        assertFalse(ApiToken.looksLikeToken("eyJhbGciOi.jwt.token"));
        assertFalse(ApiToken.looksLikeToken(null));
    }

    @Test
    void tokensAreUnique() {
        User u = user();
        assertNotEquals(ApiToken.create(u, "a", null).rawToken(), ApiToken.create(u, "a", null).rawToken());
    }
}
