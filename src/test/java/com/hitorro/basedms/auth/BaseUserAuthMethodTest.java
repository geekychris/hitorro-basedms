package com.hitorro.basedms.auth;

import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.User;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DMSSessionFactory;
import com.hitorro.basedms.session.TestSessionFactory;
import com.hitorro.util.auth.AuthResponse;
import com.hitorro.util.typesystem.BaseSessionFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Login checks only the hash, and a legacy hash is upgraded on success. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BaseUserAuthMethodTest {
    private SessionFactory sf;
    private SessionFactory previous;
    private final BaseUserAuthMethod auth = new BaseUserAuthMethod();

    @BeforeAll
    void open() {
        SecurityTestSupport.registerTypes();
        BaseSessionFactory.setFactory(new DMSSessionFactory());
        sf = SecurityTestSupport.h2("authmethod");
        previous = TestSessionFactory.useAsDefault(sf);
    }

    @AfterAll
    void close() {
        TestSessionFactory.useAsDefault(previous);
        sf.close();
    }

    private static String secret() {
        return "pw-" + UUID.randomUUID();
    }

    private String createUser(String hash) {
        String name = "user-" + UUID.randomUUID();
        User u = new User();
        com.hitorro.base.objects.SecurityTestSupport.initRoot(u);
        u.setName(name);
        u.setPasswordHash(hash);
        DMSSession s = TestSessionFactory.newSession(false);
        s.persist(u);
        s.commit();
        return name;
    }

    private String storedHash(String name) {
        DMSSession s = TestSessionFactory.newSession(false);
        try {
            return User.getUserForName(s, name).getPasswordHash();
        } finally {
            s.rollbackAndClose();
        }
    }

    @Test
    void correctPasswordLogsInWrongDoesNot() {
        String pw = secret();
        String name = createUser(PasswordHasher.get().hash(pw));
        assertTrue(auth.authenticate(name, pw).isValid());
        assertFalse(auth.authenticate(name, pw + "x").isValid());
        assertFalse(auth.authenticate("nobody-" + UUID.randomUUID(), pw).isValid());
    }

    @Test
    void userWithNoHashCannotLogIn() {
        String name = createUser(null);
        assertFalse(auth.authenticate(name, secret()).isValid());
        assertFalse(auth.authenticate(name, "").isValid());
    }

    @Test
    void legacyUnprefixedHashVerifiesAndIsUpgraded() {
        String pw = secret();
        String name = createUser(PasswordHasher.sha256HexForTest(pw));
        assertTrue(auth.authenticate(name, pw).isValid());
        String after = storedHash(name);
        assertTrue(after.startsWith("{bcrypt}"), after);
        // still works after the upgrade
        assertTrue(auth.authenticate(name, pw).isValid());
        assertFalse(auth.authenticate(name, pw + "x").isValid());
    }

    @Test
    void changePasswordStoresOnlyAHash() {
        String oldPw = secret();
        String newPw = secret();
        String name = createUser(PasswordHasher.get().hash(oldPw));
        AuthResponse r = auth.changePassword(name, oldPw, newPw);
        assertTrue(r.isValid());
        String stored = storedHash(name);
        assertTrue(stored.startsWith("{bcrypt}"));
        assertFalse(stored.contains(newPw));
        assertTrue(auth.authenticate(name, newPw).isValid());
        assertFalse(auth.authenticate(name, oldPw).isValid());
        // wrong old password changes nothing
        assertFalse(auth.changePassword(name, "wrong", secret()).isValid());
        assertTrue(auth.authenticate(name, newPw).isValid());
    }
}
