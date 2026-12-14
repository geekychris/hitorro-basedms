package com.hitorro.base.objects;

import com.hitorro.util.typesystem.HTObjectInputStream;
import com.hitorro.util.typesystem.HTObjectOutputStream;
import com.hitorro.util.typesystem.HTSerializable;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Folder and Content moved to schema version 2 in 4.4.0. Streams are call recordings (as in UserSerializationTest): a
 * version 1 stream is a version 2 recording without the fields 2 added and with the version slot set back to 1.
 */
class FolderSerializationCompatTest {
    private record Call(String method, Object value) {
    }

    private static List<Call> record(HTSerializable o) throws Exception {
        List<Call> calls = new ArrayList<>();
        HTObjectOutputStream os = (HTObjectOutputStream) Proxy.newProxyInstance(
                FolderSerializationCompatTest.class.getClassLoader(), new Class<?>[]{HTObjectOutputStream.class},
                (proxy, m, args) -> {
                    if (m.getName().startsWith("write")) {
                        calls.add(new Call(m.getName(), args != null && args.length > 0 ? args[0] : null));
                    }
                    return m.getReturnType() == boolean.class ? (Object) false : null;
                });
        o.serialize(os);
        if (o instanceof Folder) {
            // Container and VersionableObject write the version of the subclass in their own slot (as before 4.4.0, see
            // UserSerializationTest); the Container slot is put back to its own layout version so its fields are read
            calls.set(1, new Call("writeInt", Container.SerializationVersion));
        }
        return calls;
    }

    private static void replay(List<Call> calls, HTSerializable target) throws Exception {
        int[] pos = {0};
        HTObjectInputStream is = (HTObjectInputStream) Proxy.newProxyInstance(
                FolderSerializationCompatTest.class.getClassLoader(), new Class<?>[]{HTObjectInputStream.class},
                (proxy, m, args) -> {
                    if (!m.getName().startsWith("read") || pos[0] >= calls.size()) {
                        return defaultFor(m.getReturnType());
                    }
                    Call c = calls.get(pos[0]++);
                    return c.value() == null ? defaultFor(m.getReturnType()) : coerce(c.value(), m.getReturnType());
                });
        target.deserialize(is);
        assertEquals(calls.size(), pos[0], "the stream must be read to the end");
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
        return null;
    }

    private static class IdentifiedFolder extends Folder {
        IdentifiedFolder() {
            this.id = 7L;
        }
    }

    private static class IdentifiedContent extends Content {
        IdentifiedContent() {
            this.id = 8L;
        }
    }

    private static Folder folder() {
        Folder f = new IdentifiedFolder();
        SecurityTestSupport.initRoot(f);
        f.setName("Specs");
        f.setIsRootLevel(false);
        f.setPath("/Projects/Hitorro/Specs");
        return f;
    }

    private static Content content() {
        Content c = new IdentifiedContent();
        c.setGuid(SecurityTestSupport.typeCode(Content.class) + ":x");
        c.setOriginalFileName("a.pdf");
        c.setStoreName("s");
        c.setPageModifier("thumb_256");
        c.setRenditionStatus(Content.RenditionReady);
        c.setRenditionAttempts(2);
        c.setSourceContentId(41L);
        c.setFormatOnly(new Format("png_thumb", "image/png", "png", true, null));
        return c;
    }

    @Test
    void aFolderVersion2StreamRoundTripsPath() throws Exception {
        List<Call> calls = record(folder());
        assertEquals(2, calls.get(0).value());
        Folder back = new IdentifiedFolder();
        replay(calls, back);
        assertEquals("Specs", back.getName());
        assertEquals("/Projects/Hitorro/Specs", back.getPath());
    }

    @Test
    void aFolderVersion1StreamStillLoads() throws Exception {
        List<Call> v2 = record(folder());
        List<Call> v1 = new ArrayList<>(v2.subList(0, v2.size() - 2));   // no path, no parent folder
        v1.set(0, new Call("writeInt", 1));
        Folder back = new IdentifiedFolder();
        replay(v1, back);
        assertEquals("Specs", back.getName());
        assertNull(back.getPath());
        assertNull(back.getParentFolder());
    }

    @Test
    void aContentVersion2StreamRoundTripsFormatPageModifierAndStatus() throws Exception {
        List<Call> calls = record(content());
        assertEquals(2, calls.get(0).value());
        Content back = new IdentifiedContent();
        replay(calls, back);
        assertEquals("thumb_256", back.getPageModifier());
        assertEquals("png_thumb", back.getFormatNameFromStream());
        assertEquals(Content.RenditionReady, back.getRenditionStatus());
        assertEquals(2, back.getRenditionAttempts());
        assertEquals(41L, back.getSourceContentId());
    }

    @Test
    void aContentVersion1StreamStillLoads() throws Exception {
        List<Call> v2 = record(content());
        List<Call> v1 = new ArrayList<>(v2.subList(0, v2.size() - 6));
        v1.set(0, new Call("writeInt", 1));
        Content back = new IdentifiedContent();
        replay(v1, back);
        assertEquals("a.pdf", back.getOriginalFileName());
        assertNull(back.getPageModifier());
        assertNull(back.getRenditionStatus());
    }
}
