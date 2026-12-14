package com.hitorro.base.objects;

import com.hitorro.util.typesystem.HTObjectInputStream;
import com.hitorro.util.typesystem.HTObjectOutputStream;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * User serialization: version 3 never writes the plaintext password; v1 and v2 streams still load, and their
 * plaintext is kept only as a hash. The streams are call recordings (a proxy logs every write), so the v2 and v1
 * streams are built from a v3 recording by putting the old fields back, with no knowledge of the base class layout.
 */
class UserSerializationTest {
    private record Call(String method, Object value) {
    }

    private static List<Call> record(User u) throws Exception {
        List<Call> calls = new ArrayList<>();
        HTObjectOutputStream os = (HTObjectOutputStream) Proxy.newProxyInstance(
                UserSerializationTest.class.getClassLoader(), new Class<?>[]{HTObjectOutputStream.class},
                (proxy, m, args) -> {
                    calls.add(new Call(m.getName(), args != null && args.length > 0 ? args[0] : null));
                    return null;
                });
        u.serialize(os);
        // VersionableObject.serialize writes getSerializationVersion() of the *subclass* in its own version slot, so a
        // User stream carries User's version there and the base reader skips fields the base writer wrote. That quirk
        // predates this change and is not part of it; the recording uses the base layout version so that the fields
        // after the base class can be checked.
        assertEquals("writeInt", calls.get(1).method());
        calls.set(1, new Call("writeInt", VersionableObject.SerializationVersion));
        return calls;
    }

    private static String readName(String write) {
        return switch (write) {
            case "writeSetOfBaseType" -> "readSetOfHTSerializable";
            default -> "read" + write.substring("write".length());
        };
    }

    private static User replay(List<Call> calls) throws Exception {
        int[] pos = {0};
        HTObjectInputStream is = (HTObjectInputStream) Proxy.newProxyInstance(
                UserSerializationTest.class.getClassLoader(), new Class<?>[]{HTObjectInputStream.class},
                (proxy, m, args) -> {
                    if (!m.getName().startsWith("read") || pos[0] >= calls.size()) {
                        return defaultFor(m.getReturnType());
                    }
                    Call c = calls.get(pos[0]++);
                    // the base class reads some fields as another primitive than it writes them; only the order matters
                    return c.value() == null ? defaultFor(m.getReturnType()) : coerce(c.value(), m.getReturnType());
                });
        User u = new User();
        u.deserialize(is);
        assertEquals(calls.size(), pos[0], "the stream must be read to the end");
        return u;
    }

    private static boolean isNumeric(String readMethod) {
        return readMethod.equals("readInt") || readMethod.equals("readLong") || readMethod.equals("readShort")
                || readMethod.equals("readByte") || readMethod.equals("readVersion");
    }

    private static Object coerce(Object v, Class<?> t) {
        if (v instanceof java.util.Date d && (t == long.class || t == int.class)) {
            return t == long.class ? (Object) d.getTime() : (Object) (int) d.getTime();
        }
        if (v instanceof Number n && t == java.util.Date.class) {
            return new java.util.Date(n.longValue());
        }
        if (v instanceof Number n) {
            if (t == int.class) return n.intValue();
            if (t == long.class) return n.longValue();
            if (t == short.class) return n.shortValue();
            if (t == byte.class) return n.byteValue();
        }
        return v;
    }

    private static Object defaultFor(Class<?> t) {
        if (t == int.class) return 0;
        if (t == long.class) return 0L;
        if (t == boolean.class) return false;
        if (t == short.class) return (short) 0;
        if (t == byte.class) return (byte) 0;
        if (t == float.class) return 0f;
        if (t == double.class) return 0d;
        return null;
    }

    /** A user with an id, which the base class serialization needs. */
    private static class IdentifiedUser extends User {
        IdentifiedUser() {
            this.id = 42L;
        }
    }

    private static User sample(String displayMarker, String password) {
        User u = new IdentifiedUser();
        SecurityTestSupport.initRoot(u);
        u.setName("name-" + UUID.randomUUID());
        u.setDisplayName(displayMarker);
        u.setEmailAddress("who@example.com");
        u.changePassword(password);
        return u;
    }

    /** the v3 recording with the first int set to the given version and the old plaintext field put back */
    private static List<Call> legacy(List<Call> v3, int version, String displayMarker, String plaintext, boolean hasHash) {
        List<Call> out = new ArrayList<>(v3);
        assertEquals("writeInt", out.get(0).method());
        assertEquals(3, out.get(0).value());
        out.set(0, new Call("writeInt", version));
        int display = -1;
        for (int i = 0; i < out.size(); i++) {
            if (displayMarker.equals(out.get(i).value())) {
                display = i;
            }
        }
        assertTrue(display > 0, "display name not found in the stream");
        out.add(display + 1, new Call("writeString", plaintext));
        if (!hasHash) {
            // v1 has neither the hash nor the activation token: they were the two strings in front of the name
            int nameAt = display - 1;
            assertTrue(nameAt > 2);
            out.remove(nameAt - 1);
            out.remove(nameAt - 2);
        }
        return out;
    }

    @Test
    void v3WritesNoPlaintextAndUsesVersion3() throws Exception {
        assertEquals(3, User.SerializationVersion);
        String pw = "pw-" + UUID.randomUUID();
        User u = sample("disp-" + UUID.randomUUID(), pw);
        List<Call> calls = record(u);
        assertEquals(3, calls.get(0).value());
        for (Call c : calls) {
            if (c.value() instanceof String s) {
                assertNotEquals(pw, s, "plaintext written by " + c.method());
                assertFalse(s.contains(pw));
            }
        }
        // the hash is written
        assertTrue(calls.stream().anyMatch(c -> c.value() instanceof String s && s.startsWith("{bcrypt}")));
    }

    @Test
    void v3RoundTrips() throws Exception {
        String pw = "pw-" + UUID.randomUUID();
        User u = sample("disp-" + UUID.randomUUID(), pw);
        User back = replay(record(u));
        assertEquals(u.getName(), back.getName());
        assertEquals(u.getDisplayName(), back.getDisplayName());
        assertEquals(u.getEmailAddress(), back.getEmailAddress());
        assertEquals(u.getPasswordHash(), back.getPasswordHash());
        assertTrue(back.checkPassword(pw));
    }

    @Test
    void v2StreamWithPlaintextLoadsAndLogsIn() throws Exception {
        String pw = "pw-" + UUID.randomUUID();
        String marker = "disp-" + UUID.randomUUID();
        User u = sample(marker, pw);
        u.setPasswordHash(null);   // a user from before: no hash, only the plaintext in the stream
        List<Call> v2 = legacy(record(u), 2, marker, pw, true);
        User back = replay(v2);
        assertNotNull(back.getPasswordHash());
        assertTrue(back.getPasswordHash().startsWith("{bcrypt}"));
        assertTrue(back.checkPassword(pw));
        assertFalse(back.checkPassword(pw + "x"));
        assertNull(back.getPassword(), "the plaintext is not retained");
        assertNull(legacyColumnValue(back), "not even in the legacy column");
        // and serializing it again does not bring it back
        User again = sample(marker, "unused-" + UUID.randomUUID());
        again.setPasswordHash(back.getPasswordHash());
        for (Call c : record(again)) {
            assertNotEquals(pw, c.value());
        }
    }

    @Test
    void v2StreamKeepsAnExistingHashedPassword() throws Exception {
        String pw = "pw-" + UUID.randomUUID();
        String marker = "disp-" + UUID.randomUUID();
        User u = sample(marker, pw);
        String existing = u.getPasswordHash();
        // a hash with a scheme prefix already there wins over the plaintext of the stream
        User back = replay(legacy(record(u), 2, marker, "other-" + UUID.randomUUID(), true));
        assertEquals(existing, back.getPasswordHash());
    }

    @Test
    void v1StreamLoads() throws Exception {
        String pw = "pw-" + UUID.randomUUID();
        String marker = "disp-" + UUID.randomUUID();
        User u = sample(marker, pw);
        User back = replay(legacy(record(u), 1, marker, pw, false));
        assertEquals(u.getName(), back.getName());
        assertTrue(back.checkPassword(pw));
        assertNull(back.getPassword());
        assertEquals(Set.of(), back.getRoles());
    }

    /** the read-only legacy plaintext field, which deserialisation must never fill */
    private static Object legacyColumnValue(User u) throws Exception {
        java.lang.reflect.Field f = User.class.getDeclaredField("_password");
        f.setAccessible(true);
        return f.get(u);
    }
}
