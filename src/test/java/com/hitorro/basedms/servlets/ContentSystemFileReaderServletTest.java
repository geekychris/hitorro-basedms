package com.hitorro.basedms.servlets;

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.security.DMSPrincipal;
import com.hitorro.basedms.session.DMSRealmSecurityModel;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DbMatrixTest;
import com.hitorro.basedms.session.TestSessionFactory;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.hibernate.Session;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The servlet answers a visible content with 200 and its bytes, and a content outside the principal's realm exactly
 * like one that does not exist: 404 with nothing else. H2 here, PostgreSQL and MySQL via the subclasses of the
 * matrix are not needed for the servlet logic itself.
 */
class ContentSystemFileReaderServletTest extends DbMatrixTest {
    private static final byte[] BYTES = "the bytes of the content".getBytes(StandardCharsets.UTF_8);
    private static final DMSPrincipal ALICE = new DMSPrincipal("alice", "alice", Set.of(), "r1");
    private static final DMSPrincipal EVE = new DMSPrincipal("eve", "eve", Set.of(), "r3");

    private Content content;

    @BeforeAll
    void seed() {
        Document d = SecurityTestSupport.document("with content");
        content = SecurityTestSupport.content("file.txt");
        d.getContents().add(content);
        DMSSession s = newSession();
        s.persist(d);
        s.commit();
        try (Session h = sessionFactory.openSession()) {
            h.doWork(c -> {
                try (var ps = c.prepareStatement("update versionable_object set realm = ? where guid = ?")) {
                    ps.setString(1, "r1");
                    ps.setString(2, d.getGuid());
                    ps.executeUpdate();
                }
            });
        }
    }

    private static final class Result {
        int status = 200;
        String message;
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        final Map<String, String> headers = new HashMap<>();
    }

    private Result get(DMSPrincipal principal, String pathInfo) throws Exception {
        List<DMSSession> opened = new ArrayList<>();
        ContentSystemFileReaderServlet servlet = new ContentSystemFileReaderServlet() {
            @Override
            protected DMSSession openSession(HttpServletRequest request) {
                DMSSession s = TestSessionFactory.newSession(false);
                opened.add(s);
                s.setSecurityModel(DMSRealmSecurityModel.me);
                s.setPrincipal(principal);
                return s;
            }

            @Override
            protected InputStream openStream(DMSSession session, Content c) throws Exception {
                // the store is not part of this test: the access check is, and openContent does it before the store
                if (!session.canReadContent(c)) {
                    throw new com.hitorro.basedms.exceptions.AccessDeniedException("no");
                }
                return new ByteArrayInputStream(BYTES);
            }
        };
        Result r = new Result();
        HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (p, m, a) -> m.getName().equals("getPathInfo") ? pathInfo : null);
        HttpServletResponse resp = (HttpServletResponse) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{HttpServletResponse.class}, (p, m, a) -> {
                    switch (m.getName()) {
                        case "sendError" -> {
                            r.status = (Integer) a[0];
                            r.message = a.length > 1 ? (String) a[1] : null;
                        }
                        case "setHeader" -> r.headers.put((String) a[0], (String) a[1]);
                        case "getOutputStream" -> {
                            return new ServletOutputStream() {
                                public boolean isReady() {
                                    return true;
                                }

                                public void setWriteListener(WriteListener l) {
                                }

                                public void write(int b) {
                                    r.body.write(b);
                                }
                            };
                        }
                        default -> {
                        }
                    }
                    return null;
                });
        try {
            java.lang.reflect.Method m = ContentSystemFileReaderServlet.class.getDeclaredMethod("doGet", HttpServletRequest.class, HttpServletResponse.class);
            m.setAccessible(true);
            m.invoke(servlet, req, resp);
        } finally {
            opened.forEach(DMSSession::rollbackAndClose);
        }
        return r;
    }

    @Test
    void visibleContentStreamsWith200() throws Exception {
        Result r = get(ALICE, "/" + content.getGuid() + ".txt");
        assertEquals(200, r.status);
        assertArrayEquals(BYTES, r.body.toByteArray());
    }

    @Test
    void downloadPrefixSetsTheDispositionHeader() throws Exception {
        Result r = get(ALICE, "/download/" + content.getGuid() + ".txt");
        assertEquals(200, r.status);
        assertTrue(r.headers.get("Content-Disposition").contains("file.txt"));
    }

    @Test
    void contentOutsideTheRealmIsA404LikeAnUnknownId() throws Exception {
        Result hidden = get(EVE, "/" + content.getGuid() + ".txt");
        Result unknown = get(EVE, "/" + SecurityTestSupport.content("x").getGuid() + ".txt");
        assertEquals(404, hidden.status);
        assertEquals(404, unknown.status);
        assertEquals(unknown.message, hidden.message, "no difference to tell the two apart");
        assertEquals(0, hidden.body.size());
        // anonymous too
        assertEquals(404, get(DMSPrincipal.ANONYMOUS, "/" + content.getGuid() + ".txt").status);
    }

    @Test
    void aGuidThatIsNotAContentIs404() throws Exception {
        assertEquals(404, get(ALICE, "/nothing").status);
        assertEquals(404, get(ALICE, "").status);
    }
}
