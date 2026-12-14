package com.hitorro.basedms.security;

import com.hitorro.base.objects.ApiToken;
import com.hitorro.base.objects.Container;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.User;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.session.DMSOpenSecurityModel;
import com.hitorro.basedms.session.DMSRealmSecurityModel;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DMSSessionFactory;
import com.hitorro.basedms.session.DbMatrixTest;
import com.hitorro.basedms.session.TestSessionFactory;
import com.hitorro.util.typesystem.BaseSessionFactory;
import org.hibernate.Session;
import org.hibernate.query.Query;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HITORRO-80: a plain {@code createQuery(...).list()} is secured. A principal without read access gets nothing, one
 * with access gets its realm and the realm-less rows, an administrator everything; raw SQL and JDBC are for system
 * sessions. H2 here, PostgreSQL and MySQL in the subclasses.
 */
class QueryPathSecurityTest extends DbMatrixTest {
    static final DMSPrincipal ALICE = new DMSPrincipal("alice", "alice", Set.of("editor"), "r1");
    static final DMSPrincipal OUTSIDER = new DMSPrincipal("eve", "eve", Set.of(), "r3");
    static final DMSPrincipal NOREALM = new DMSPrincipal("nora", "nora", Set.of(), null);
    static final DMSPrincipal ADMIN = new DMSPrincipal("root", "root", Set.of("admin"), "r9");

    private static final String DOC = "com.hitorro.base.objects.Document";

    private Document docA;      // realm r1
    private Document docB;      // realm r2
    private Document docN;      // no realm
    private Container container;

    private void setRealm(String guid, String realm) {
        try (Session h = sessionFactory.openSession()) {
            h.doWork(c -> {
                try (var ps = c.prepareStatement("update versionable_object set realm = ? where guid = ?")) {
                    ps.setString(1, realm);
                    ps.setString(2, guid);
                    assertEquals(1, ps.executeUpdate());
                }
            });
        }
    }

    @BeforeAll
    void seed() {
        docA = SecurityTestSupport.document("a");
        docB = SecurityTestSupport.document("b");
        docN = SecurityTestSupport.document("n");
        container = new Container();
        SecurityTestSupport.initRoot(container);
        container.setQueryString("from com.hitorro.base.objects.VersionableObject s join s.containers c where c.id = :id");
        User owner = new User();
        SecurityTestSupport.initRoot(owner);
        owner.setName("owner-" + UUID.randomUUID());
        DMSSession s = newSession();
        s.persist(container);
        s.persist(docA);
        s.persist(docB);
        s.persist(docN);
        s.persist(owner);
        s.commit();
        s = newSession();
        s.persist(ApiToken.create(owner, "t", null).token());
        com.hitorro.base.objects.Store st = new com.hitorro.base.objects.Store();
        st.setName("qp-" + UUID.randomUUID()); st.setStoreType("File"); st.setRootPath("file:/tmp/none"); st.setDocRoot("/docs");
        s.saveOrUpdate(st);
        s.commit();
        setRealm(docA.getGuid(), "r1");
        setRealm(docB.getGuid(), "r2");
    }

    private final List<DMSSession> opened = new ArrayList<>();

    private DMSSession open() {
        DMSSession s = TestSessionFactory.newSession(false);
        opened.add(s);
        return s;
    }

    @AfterEach
    void closeSessions() {
        for (DMSSession s : opened) {
            try {
                s.rollbackAndClose();
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        opened.clear();
    }

    @Test
    void getSystemSessionRefusedFromOutsideTheCore() {
        // this test class is loaded from target/test-classes, not from the factory's code source
        assertThrows(SecurityException.class,
                () -> ((DMSSessionFactory) BaseSessionFactory.getFactory()).getSystemSession());
    }

    private DMSSession as(DMSPrincipal p) {
        DMSSession s = open();
        s.setSecurityModel(DMSRealmSecurityModel.me);
        s.setPrincipal(p);
        return s;
    }

    private DMSSession system() {
        DMSSession s = com.hitorro.basedms.session.SystemSessions.open();
        opened.add(s);
        return s;
    }

    private static Set<String> guids(List<?> l) {
        return l.stream().map(o -> ((VersionableObject) o).getGuid()).collect(Collectors.toSet());
    }

    private Set<String> all() {
        return Set.of(docA.getGuid(), docB.getGuid(), docN.getGuid());
    }

    @SuppressWarnings("unchecked")
    @Test
    void plainCreateQueryReturnsNothingWithoutReadAccess() {
        String hql = "from " + DOC;
        assertTrue(as(DMSPrincipal.ANONYMOUS).createQuery(hql).list().isEmpty());
        assertTrue(as(DMSPrincipal.ANONYMOUS).createQuery(hql, Document.class).list().isEmpty());
        assertTrue(as(DMSPrincipal.ANONYMOUS).createQuery(hql).stream().toList().isEmpty());
        // a security-on session nobody set a principal on is anonymous
        DMSSession bare = open();
        bare.setSecurityModel(DMSRealmSecurityModel.me);
        assertTrue(bare.createQuery(hql).list().isEmpty());

        closeSessions();
        // principal in another realm: only what has no realm
        assertEquals(Set.of(docN.getGuid()), guids(as(OUTSIDER).createQuery(hql).list()));
        assertEquals(Set.of(docN.getGuid()), guids(as(OUTSIDER).createQuery(hql, Document.class).list()));
        assertEquals(Set.of(docN.getGuid()), guids(as(OUTSIDER).createQuery(hql).getResultList()));
        assertEquals(Set.of(docN.getGuid()), guids(as(NOREALM).createQuery(hql).list()));
        closeSessions();
        // same realm
        assertEquals(Set.of(docA.getGuid(), docN.getGuid()), guids(as(ALICE).createQuery(hql).list()));
        assertEquals(Set.of(docA.getGuid(), docN.getGuid()),
                as(ALICE).createQuery(hql).stream().map(o -> ((VersionableObject) o).getGuid()).collect(Collectors.toSet()));
        closeSessions();
        // administrator
        assertEquals(all(), guids(as(ADMIN).createQuery(hql).list()));
        // the simple entity name resolves too
        assertEquals(Set.of(docN.getGuid()), guids(as(OUTSIDER).createQuery("from Document").list()));

        closeSessions();
        // by guid, a filtered out row is not found; unique/single result forms
        String byGuid = "from " + DOC + " d where d.guid = :g";
        assertNull(as(OUTSIDER).createQuery(byGuid).setParameter("g", docA.getGuid()).uniqueResult());
        assertNotNull(as(ALICE).createQuery(byGuid).setParameter("g", docA.getGuid()).uniqueResult());
        assertTrue(as(OUTSIDER).createQuery(byGuid).setParameter("g", docA.getGuid()).uniqueResultOptional().isEmpty());
        assertNull(as(OUTSIDER).createQuery(byGuid, Document.class).setParameter("g", docA.getGuid()).getSingleResultOrNull());
        assertThrows(jakarta.persistence.NoResultException.class,
                () -> as(OUTSIDER).createQuery(byGuid, Document.class).setParameter("g", docA.getGuid()).getSingleResult());

        closeSessions();
        // paging stays inside what is readable
        Query<Document> paged = as(OUTSIDER).createQuery(hql + " d order by d.id", Document.class).setMaxResults(1);
        assertEquals(Set.of(docN.getGuid()), guids(paged.list()));
        Query<Document> second = as(OUTSIDER).createQuery(hql + " d order by d.id", Document.class).setFirstResult(1).setMaxResults(5);
        assertTrue(second.list().isEmpty());

        closeSessions();
        // an aggregate counts only what is readable
        assertEquals(1L, as(OUTSIDER).createQuery("select count(d) from " + DOC + " d").uniqueResult());
        assertEquals(3L, as(ADMIN).createQuery("select count(d) from " + DOC + " d").uniqueResult());

        closeSessions();
        // an or in the caller's where cannot widen it
        assertEquals(Set.of(docN.getGuid()), guids(as(OUTSIDER).createQuery("from " + DOC + " d where d.guid = :a or 1 = 1")
                .setParameter("a", docA.getGuid()).list()));
        closeSessions();
        // filtering also applies through the older entry points
        List<Object> viaGetObjects = new ArrayList<>();
        as(OUTSIDER).getObjects("from " + DOC + " d", viaGetObjects);
        assertEquals(Set.of(docN.getGuid()), guids(viaGetObjects));
        // the unsecured form is explicitly named and sees everything
        assertEquals(all(), guids(as(OUTSIDER).createUnsecuredQuery(hql).list()));
    }

    @Test
    void joinedAndSelectedEntitiesAreFiltered() {
        // the root (Container, realm-less) is readable; the Document is reached through a second root
        String join = "select d from Container k, " + DOC + " d where d.guid in (:g)";
        List<?> rows = as(OUTSIDER).createQuery(join, Document.class).setParameterList("g", all()).list();
        assertEquals(Set.of(docN.getGuid()), guids(rows));
        // a select list with several entities: a row is dropped if any of its entities is denied
        List<?> pairs = as(OUTSIDER).createQuery("select k, d from Container k, " + DOC + " d where d.guid in (:g)")
                .setParameterList("g", all()).list();
        assertEquals(1, pairs.size());
        assertEquals(docN.getGuid(), ((Document) ((Object[]) pairs.get(0))[1]).getGuid());
        assertEquals(all(), guids(as(ADMIN).createQuery(join, Document.class).setParameterList("g", all()).list()));
    }

    @Test
    void scalarsThroughAJoinOrSecondRootAreRefused() {
        // the post-filter judges entities only: a scalar, path or aggregate of a joined entity would escape it
        DMSSession outsider = as(OUTSIDER), alice = as(ALICE), admin = as(ADMIN);
        for (String q : new String[]{
                "select d.guid from Container k, " + DOC + " d",
                "select k.id, d.guid from Container k, " + DOC + " d",
                "select count(d) from Container k, " + DOC + " d",
                "select d.guid from com.hitorro.base.objects.Store st, " + DOC + " d",
                "select c.id from " + DOC + " d join d.containers c",
                "select /* x */ d from Container k, " + DOC + " d"}) {
            assertThrows(SecurityException.class, () -> outsider.createQuery(q).list(), q);
            assertThrows(SecurityException.class, () -> alice.createQuery(q).list(), q);
            assertDoesNotThrow(() -> admin.createQuery(q).list(), q);
        }
        assertEquals(all(), new java.util.HashSet<>(admin.createQuery("select d.guid from Container k, " + DOC + " d").list()));
        // an aggregate of the (filtered) root next to a join is allowed: it counts readable roots only
        assertDoesNotThrow(() -> outsider.createQuery("select count(d) from " + DOC + " d join d.containers c").list());
        // entity aliases stay allowed (and are post-filtered), as do scalars without a join
        assertEquals(Set.of(docN.getGuid()), guids(outsider.createQuery("select distinct d from Container k, " + DOC + " d").list()));
        assertEquals(Set.of(docN.getGuid()), new java.util.HashSet<>(outsider.createQuery("select d.guid from " + DOC + " d").list()));
    }

    @Test
    void nonVersionableRootIsNotRealmFiltered() {
        // Store has no realm column: no predicate is added (it would not compile) and a named principal sees rows
        String stores = "from com.hitorro.base.objects.Store";
        List<?> all = as(ADMIN).createQuery(stores).list();
        assertFalse(all.isEmpty());
        assertEquals(all.size(), as(OUTSIDER).createQuery(stores).list().size());
        // ApiToken has no realm either, but plain queries on tokens are administrator-only
        String tokens = "from com.hitorro.base.objects.ApiToken";
        assertFalse(as(ADMIN).createQuery(tokens).list().isEmpty());
        assertTrue(as(OUTSIDER).createQuery(tokens).list().isEmpty());
        assertTrue(as(ALICE).createQuery("from ApiToken", ApiToken.class).list().isEmpty());
        // anonymous is denied everything, tokens included
        assertTrue(as(DMSPrincipal.ANONYMOUS).createQuery(tokens).list().isEmpty());
        assertTrue(as(DMSPrincipal.ANONYMOUS).createQuery(stores).list().isEmpty());
    }

    @Test
    void unanalysableHqlFailsClosed() {
        String union = "select d.guid from " + DOC + " d where d.guid = :a union select e.guid from " + DOC + " e";
        assertThrows(SecurityException.class, () -> as(OUTSIDER).createQuery(union));
        assertThrows(SecurityException.class, () -> as(OUTSIDER).createQuery(union));
        assertThrows(SecurityException.class, () -> as(OUTSIDER).createQuery("from " + DOC + " join contents c"));
        assertThrows(SecurityException.class, () -> as(OUTSIDER).createQuery("from " + DOC + " d where d.id = 1) or (1 = 1"));
        assertThrows(SecurityException.class, () -> as(OUTSIDER).createQuery("from " + DOC + " d /* unterminated"));
        // not for an administrator, nor with security off
        assertDoesNotThrow(() -> as(ADMIN).createQuery(union));
        assertDoesNotThrow(() -> open().createQuery(union));
        assertEquals(1, as(ADMIN).createQuery(
                "select d.guid from " + DOC + " d where d.guid = :a union select e.guid from " + DOC + " e where e.guid = :a")
                .setParameter("a", docA.getGuid()).list().size());
    }

    @Test
    void securityOffCreateQueryUnchanged() {
        DMSSession s = open();
        Query<?> q = s.createQuery("from " + DOC);
        assertFalse(Proxy.isProxyClass(q.getClass()), "no wrapper with the open model");
        assertEquals(all(), guids(q.list()));
        assertEquals(3, s.findAll(Document.class).size());
        // an administrator with security on gets the raw query too
        assertFalse(Proxy.isProxyClass(as(ADMIN).createQuery("from " + DOC).getClass()));
    }

    @Test
    void parameterisedFindAllAndFindOne() {
        Map<String, Object> g = DMSSession.params("g", docA.getGuid());
        assertEquals(Set.of(docA.getGuid()), guids(as(ALICE).findAll(Document.class, "where guid = :g", g)));
        assertTrue(as(OUTSIDER).findAll(Document.class, "where guid = :g", g).isEmpty());
        assertNull(as(OUTSIDER).findOne(Document.class, "where guid = :g", g));
        assertNotNull(as(ALICE).findOne(Document.class, "where guid = :g", g));
        assertNotNull(as(ADMIN).findOne(Document.class, "where guid = :g", g));
        assertEquals(3, as(ADMIN).findAll(Document.class).size());
        // more than one match: findOne says null, findFirst takes the first
        DMSSession admin = as(ADMIN);
        assertNull(admin.findOne(Document.class, "where guid in (:a, :b)", DMSSession.params("a", docA.getGuid(), "b", docB.getGuid())));
        assertNotNull(admin.findFirst(Document.class, "where guid in (:a, :b) order by id", DMSSession.params("a", docA.getGuid(), "b", docB.getGuid())));
        // the value is data, whatever it holds
        assertNull(admin.findOne(Document.class, "where guid = :g", DMSSession.params("g", "x' or '1'='1")));
        assertEquals(0, admin.findAll(Document.class, "where guid = :g", DMSSession.params("g", "x'; drop table versionable_object; --")).size());

        // literals, comments, a missing or an unused parameter are refused
        for (String bad : new String[]{"where guid = 'x'", "where guid = \"x\"", "where guid = :g; delete from Document",
                "where guid = :g -- c", "where guid = :g /* c */", "where guid = :g // c", "where guid = `x`", "where guid = \\x"}) {
            assertThrows(IllegalArgumentException.class, () -> admin.findAll(Document.class, bad, g), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> admin.findAll(Document.class, "where guid = :missing", g));
        assertThrows(IllegalArgumentException.class, () -> admin.findAll(Document.class, "where guid = :g", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> admin.findAll(Document.class, "", g));
        // positional helper matches the older :a, :b convention
        assertEquals(Map.of("a", "x", "b", "y"), DMSSession.positional("x", "y"));
        assertTrue(DMSSession.positional((Object[]) null).isEmpty());
    }

    @Test
    void doJdbcWorkRefusedForNonSystemPrincipal() {
        List<DMSSession> refused = new ArrayList<>();
        refused.add(as(ADMIN));
        refused.add(as(ALICE));
        refused.add(as(DMSPrincipal.ANONYMOUS));
        refused.add(open());
        DMSSession forged = as(new DMSPrincipal("system", "system", Set.of("admin"), null));
        refused.add(forged);
        DMSSession off = open();
        off.setSecurityModel(DMSOpenSecurityModel.m);
        off.setUser("system", "system", null, DMSOpenSecurityModel.m);
        refused.add(off);
        for (DMSSession s : refused) {
            assertFalse(s.isSystemSession());
            assertThrows(SecurityException.class, () -> s.doJdbcWork(c -> null));
            assertThrows(SecurityException.class, () -> s.createSQLQuery("select 1"));
        }
        // the system session may
        DMSSession sys = system();
        assertTrue(sys.isSystemSession());
        assertSame(DMSPrincipal.SYSTEM, sys.getPrincipal());
        boolean[] ran = {false};
        sys.doJdbcWork(c -> {
            try (var st = c.createStatement(); var rs = st.executeQuery("select 1")) {
                assertTrue(rs.next());
                ran[0] = true;
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
        assertTrue(ran[0]);
        assertEquals(1, sys.createSQLQuery("select 1 as x").list().size());
        // and still sees everything through createQuery with security on
        sys.setSecurityModel(DMSRealmSecurityModel.me);
        assertEquals(all(), guids(sys.createQuery("from " + DOC).list()));
    }
}
