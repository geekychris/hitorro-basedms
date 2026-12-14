package com.hitorro.basedms.security;

import com.hitorro.base.objects.Container;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.User;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.base.typesystem.accessors.GuidAccessor;
import com.hitorro.basedms.DMSQueryIterator;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.session.DMSOpenSecurityModel;
import com.hitorro.basedms.session.DMSRealmSecurityModel;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DbMatrixTest;
import com.hitorro.basedms.session.TestSessionFactory;
import org.hibernate.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Every read path with security on: a user outside an object's realm cannot fetch it (by guid, from the session
 * cache, by soft reference), cannot see it in queries, container listings or DMSQueryIterator, and cannot read its
 * content; writes and deletes by the outsider are refused. Security off behaves as before. H2 here, PostgreSQL and MySQL
 * in the subclasses.
 */
class SecurityEnforcementTest extends DbMatrixTest {
    static final DMSPrincipal ALICE = new DMSPrincipal("alice", "alice", Set.of("editor"), "r1");
    static final DMSPrincipal BOB = new DMSPrincipal("bob", "bob", Set.of("editor"), "r2");
    static final DMSPrincipal OUTSIDER = new DMSPrincipal("eve", "eve", Set.of(), "r3");
    static final DMSPrincipal ADMIN = new DMSPrincipal("root", "root", Set.of("admin"), "r9");

    private Container container;
    private Document docA;      // realm r1, has content
    private Document docB;      // realm r2, has content
    private Document docN;      // no realm
    private Content contentA;
    private Content contentB;
    private Content orphan;     // content nobody owns
    private User userA;         // soft-referenced by name, realm r1
    private long hashA;
    private String all;

    private void setRealm(String table, String guid, String realm) {
        try (Session h = sessionFactory.openSession()) {
            h.doWork(c -> {
                try (var ps = c.prepareStatement("update " + table + " set realm = ? where guid = ?")) {
                    ps.setString(1, realm);
                    ps.setString(2, guid);
                    assertEquals(1, ps.executeUpdate());
                }
            });
        }
    }

    @BeforeAll
    void seed() {
        container = new Container();
        SecurityTestSupport.initRoot(container);
        container.setQueryString("from com.hitorro.base.objects.VersionableObject s join s.containers c where c.id = :id");
        docA = SecurityTestSupport.document("a");
        docB = SecurityTestSupport.document("b");
        docN = SecurityTestSupport.document("n");
        contentA = SecurityTestSupport.content("a.txt");
        contentB = SecurityTestSupport.content("b.txt");
        orphan = SecurityTestSupport.content("orphan.txt");
        userA = new User();
        SecurityTestSupport.initRoot(userA);
        userA.setName("soft-" + UUID.randomUUID());
        docA.getContents().add(contentA);
        docB.getContents().add(contentB);
        DMSSession s = newSession();
        s.persist(container);
        for (Document d : List.of(docA, docB, docN)) {
            s.persist(d);
            d.addContainer(container);
        }
        s.persist(userA);
        s.persist(orphan);
        s.commit();
        setRealm("versionable_object", docA.getGuid(), "r1");
        setRealm("versionable_object", userA.getGuid(), "r1");
        setRealm("versionable_object", docB.getGuid(), "r2");
        hashA = 7_000_000_000L + Math.abs(UUID.randomUUID().getMostSignificantBits() % 1_000_000L);
        try (Session h = sessionFactory.openSession()) {
            h.doWork(c -> {
                try (var ps = c.prepareStatement("update versionable_object set identityHash = ? where guid = ?")) {
                    ps.setLong(1, hashA);
                    ps.setString(2, docA.getGuid());
                    assertEquals(1, ps.executeUpdate());
                }
            });
        }
        all = "'" + docA.getGuid() + "','" + docB.getGuid() + "','" + docN.getGuid() + "'";
    }

    private final List<DMSSession> opened = new ArrayList<>();

    /** every session a test opens is closed after it: the test pool is small */
    private DMSSession open(boolean cache) {
        DMSSession s = TestSessionFactory.newSession(cache);
        opened.add(s);
        return s;
    }

    @AfterEach
    void closeSessions() {
        for (DMSSession s : opened) {
            try {
                s.rollbackAndClose();
            } catch (RuntimeException ignored) {
                // closing is best effort
            }
        }
        opened.clear();
    }

    private DMSSession as(DMSPrincipal p, boolean cache) {
        DMSSession s = open(cache);
        s.setSecurityModel(DMSRealmSecurityModel.me);
        s.setPrincipal(p);
        return s;
    }

    private DMSSession as(DMSPrincipal p) {
        return as(p, false);
    }

    private DMSSession securityOff() {
        return open(false);
    }

    private static Set<String> guids(List<?> l) {
        return l.stream().map(o -> ((VersionableObject) o).getGuid()).collect(Collectors.toSet());
    }

    // ---- by guid

    @Test
    void getObjectFromGuidFollowsTheRealm() {
        assertNotNull(as(ALICE).getObjectFromGuid(docA.getGuid()));
        assertNull(as(BOB).getObjectFromGuid(docA.getGuid()));
        assertNull(as(OUTSIDER).getObjectFromGuid(docA.getGuid()));
        assertNull(as(OUTSIDER).getObjectFromGuid(docB.getGuid()));
        assertNotNull(as(ADMIN).getObjectFromGuid(docA.getGuid()));
        assertNotNull(as(ADMIN).getObjectFromGuid(docB.getGuid()));
        // an object without a realm is for every signed in user
        assertNotNull(as(OUTSIDER).getObjectFromGuid(docN.getGuid()));
    }

    @Test
    void anonymousSeesNothing() {
        DMSSession s = as(DMSPrincipal.ANONYMOUS);
        assertNull(s.getObjectFromGuid(docA.getGuid()));
        assertNull(s.getObjectFromGuid(docN.getGuid()));
        // a security-on session nobody called setPrincipal on is anonymous
        DMSSession bare = open(false);
        bare.setSecurityModel(DMSRealmSecurityModel.me);
        assertTrue(bare.getPrincipal().isAnonymous());
        assertNull(bare.getObjectFromGuid(docN.getGuid()));
        List<Object> list = new ArrayList<>();
        bare.getObjects("from com.hitorro.base.objects.Document", list);
        assertTrue(list.isEmpty());
    }

    @Test
    void aSessionCacheHitIsCheckedToo() {
        DMSSession s = as(ADMIN, true);
        assertNotNull(s.getObjectFromGuid(docA.getGuid()), "loaded into the cache by the admin");
        s.setPrincipal(OUTSIDER);
        assertNull(s.getObjectFromGuid(docA.getGuid()), "the cache must not bypass the check");
        s.setPrincipal(ALICE);
        assertNotNull(s.getObjectFromGuid(docA.getGuid()));
    }

    /**
     * The soft reference path of GuidAccessor (an object found by key parts other than its guid). The TypeManager of a
     * unit test does not carry the soft fields of the app's types, so the accessor is initialised with the key part
     * "guid" on the VersionableObject type: the same query building, filtering and binding as for any soft key.
     */
    private GuidAccessor softAccessor() {
        com.hitorro.util.typesystem.TypeManager tm = com.hitorro.util.typesystem.TypeManager.getTypeManager();
        GuidAccessor ga = new GuidAccessor();
        ga.init(tm, tm.getTypeForClass(VersionableObject.class), new String[]{"guid"});
        return ga;
    }

    @Test
    void softReferencesAreFiltered() {
        GuidAccessor ga = softAccessor();
        assertNotNull(ga.getObjectSoftRef(docA.getGuid(), as(ALICE)));
        assertNull(ga.getObjectSoftRef(docA.getGuid(), as(OUTSIDER)));
        assertNull(ga.getObjectSoftRef(docA.getGuid(), as(DMSPrincipal.ANONYMOUS)));
        assertNotNull(ga.getObjectSoftRef(docA.getGuid(), as(ADMIN)));
        assertNotNull(ga.getObjectSoftRef(docN.getGuid(), as(OUTSIDER)));
        assertNotNull(ga.getObjectSoftRef(docA.getGuid(), securityOff()));
        assertNull(as(OUTSIDER).getGuidReference(com.hitorro.util.typesystem.TypeManager.getTypeManager().getTypeForClass(VersionableObject.class), docA.getGuid(), "x"));
    }

    @Test
    void identityHashLookupsAreFiltered() {
        assertEquals(docA.getGuid(), as(ALICE).getObjectGuidFromHash(hashA, false));
        assertNull(as(OUTSIDER).getObjectGuidFromHash(hashA, false));
        assertNotNull(as(ALICE).getObjectFromHash(hashA, false));
        assertNull(as(OUTSIDER).getObjectFromHash(hashA, false));
        assertNotNull(securityOff().getObjectFromHash(hashA, false));
    }

    // ---- session queries

    @Test
    void sessionQueriesOmitWhatTheUserCannotSee() {
        String hql = "from com.hitorro.base.objects.Document where guid in (" + all + ")";
        List<Object> mine = new ArrayList<>();
        as(ALICE).getObjects(hql, mine);
        assertEquals(Set.of(docA.getGuid(), docN.getGuid()), guids(mine));

        List<Object> outsiders = new ArrayList<>();
        as(OUTSIDER).getObjects(hql, outsiders);
        assertEquals(Set.of(docN.getGuid()), guids(outsiders));

        List<Object> admins = new ArrayList<>();
        as(ADMIN).getObjects(hql, admins);
        assertEquals(Set.of(docA.getGuid(), docB.getGuid(), docN.getGuid()), guids(admins));

        // the class based variants
        List<Object> byClass = new ArrayList<>();
        byClass.addAll(as(OUTSIDER).findAll(Document.class, "where guid = :a", DMSSession.params("a", docA.getGuid())));
        assertTrue(byClass.isEmpty());
        assertNull(as(OUTSIDER).findOne(Document.class, "where guid = :a", DMSSession.params("a", docA.getGuid())));
        assertNotNull(as(ALICE).findOne(Document.class, "where guid = :a", DMSSession.params("a", docA.getGuid())));
        assertNull(as(OUTSIDER).findFirst(Document.class, "where guid = :a", DMSSession.params("a", docA.getGuid())));
        assertNotNull(as(ALICE).findFirst(Document.class, "where guid = :a", DMSSession.params("a", docA.getGuid())));
        assertNull(as(OUTSIDER).getObjectElipses("from com.hitorro.base.objects.Document where guid = :a", docA.getGuid()));
    }

    @Test
    void getSingleObjectByIdIsFiltered() {
        assertNull(as(OUTSIDER).getSingleObjectById(VersionableObject.class, docA.getId()));
        assertNotNull(as(ALICE).getSingleObjectById(VersionableObject.class, docA.getId()));
    }

    // ---- container listings

    @Test
    void containerListingsOmitWhatTheUserCannotSee() {
        assertEquals(Set.of(docA.getGuid(), docN.getGuid()), guids(container.getList(as(ALICE))));
        assertEquals(Set.of(docN.getGuid()), guids(container.getList(as(OUTSIDER))));
        assertEquals(Set.of(docA.getGuid(), docB.getGuid(), docN.getGuid()), guids(container.getList(as(ADMIN))));
        assertTrue(container.getList(as(DMSPrincipal.ANONYMOUS)).isEmpty());
        // appended text lands after the filter
        List<?> appended = container.getQueryWithAppend(as(OUTSIDER), "order by s.id").list();
        assertEquals(Set.of(docN.getGuid()), guids(appended));
    }

    // ---- DMSQueryIterator

    @Test
    void dmsQueryIteratorSkipsWhatTheUserCannotSee() {
        Set<String> seen = new java.util.HashSet<>();
        DMSSession s = as(OUTSIDER);
        var q = s.createQuery("select guid from com.hitorro.base.objects.Document where guid in (:g)")
                .setParameterList("g", List.of(docA.getGuid(), docB.getGuid(), docN.getGuid()));
        DMSQueryIterator<VersionableObject> it = new DMSQueryIterator<>(q, s);
        while (it.hasNext()) {
            seen.add(it.next().getGuid());
        }
        assertEquals(Set.of(docN.getGuid()), seen);
    }

    // ---- content

    @Test
    void contentFollowsItsOwner() {
        assertNotNull(as(ALICE).retrieveContentById(contentA.getId()));
        assertNull(as(OUTSIDER).retrieveContentById(contentA.getId()));
        assertNull(as(BOB).retrieveContentById(contentA.getId()));
        assertNotNull(as(ADMIN).retrieveContentById(contentA.getId()));
        assertNotNull(as(BOB).retrieveContentById(contentB.getId()));
        assertNull(as(DMSPrincipal.ANONYMOUS).retrieveContentById(contentB.getId()));
        // a document by id
        assertNull(as(OUTSIDER).retrieveDocumentById(docA.getId()));
        assertNotNull(as(ALICE).retrieveDocumentById(docA.getId()));
        assertNull(as(OUTSIDER).retrieveObjectById(Document.class, docB.getId()));
    }

    @Test
    void contentFetchedByGuidIsFilteredToo() {
        assertNotNull(as(ALICE).getObjectFromGuid(contentA.getGuid()));
        assertNull(as(OUTSIDER).getObjectFromGuid(contentA.getGuid()));
        assertNotNull(as(ADMIN).getObjectFromGuid(contentA.getGuid()));
    }

    @Test
    void contentReadThrowsForAnOutsider() {
        Content c = securityOff().retrieveContentById(contentA.getId());
        assertNotNull(c);
        assertThrows(AccessDeniedException.class, () -> as(OUTSIDER).openContent(c));
        assertThrows(AccessDeniedException.class, () -> as(DMSPrincipal.ANONYMOUS).openContent(c));
        assertTrue(as(ALICE).canReadContent(c));
        assertTrue(as(ADMIN).canReadContent(c));
        assertFalse(as(OUTSIDER).canReadContent(c));
    }

    @Test
    void ownerlessContentIsForAdminsOnly() {
        assertNull(as(ALICE).retrieveContentById(orphan.getId()));
        assertNotNull(as(ADMIN).retrieveContentById(orphan.getId()));
    }

    // ---- writes

    @Test
    void writesAndDeletesByAnOutsiderAreRefused() {
        Document d = (Document) securityOff().getObjectFromGuid(docA.getGuid());
        DMSSession outsider = as(OUTSIDER);
        assertThrows(AccessDeniedException.class, () -> outsider.update(d));
        assertThrows(AccessDeniedException.class, () -> outsider.saveOrUpdate(d));
        assertThrows(AccessDeniedException.class, () -> outsider.delete(d));
        // an object that cannot be seen is not there to delete: no error that would tell the caller it exists
        outsider.deleteObjectIfExists(docB.getGuid());
        assertNotNull(as(ADMIN).getObjectFromGuid(docB.getGuid()));
    }

    @Test
    void anonymousCannotCreate() {
        Document d = SecurityTestSupport.document("anon");
        assertThrows(AccessDeniedException.class, () -> as(DMSPrincipal.ANONYMOUS).persist(d));
    }

    @Test
    void aUserInTheRealmMayWriteAndNewObjectsGetTheRealm() {
        Document fresh = SecurityTestSupport.document("fresh");
        DMSSession s = as(ALICE);
        s.persist(fresh);
        s.commit();
        assertEquals("r1", fresh.getRealm());
        assertNotNull(as(ALICE).getObjectFromGuid(fresh.getGuid()));
        assertNull(as(BOB).getObjectFromGuid(fresh.getGuid()));
        DMSSession u = as(ALICE);
        Document loaded = (Document) u.getObjectFromGuid(fresh.getGuid());
        loaded.setTitle("changed");
        u.saveOrUpdate(loaded);
        u.commit();
        DMSSession d = as(ALICE);
        d.delete(d.getObjectFromGuid(fresh.getGuid()));
        d.commit();
        assertNull(as(ADMIN).getObjectFromGuid(fresh.getGuid()));
    }

    // ---- security off

    @Test
    void securityOffBehavesAsBefore() {
        DMSSession s = securityOff();
        assertFalse(s.getSecurityModel().isEnabled());
        assertSame(DMSOpenSecurityModel.m, s.getSecurityModel());
        assertTrue(s.getPrincipal().isAnonymous(), "no principal is needed");
        assertNotNull(s.getObjectFromGuid(docA.getGuid()));
        assertNotNull(s.getObjectFromGuid(docB.getGuid()));
        List<Object> list = new ArrayList<>();
        s.getObjects("from com.hitorro.base.objects.Document where guid in (" + all + ")", list);
        assertEquals(3, list.size());
        assertEquals(3, container.getList(securityOff()).size());
        assertNotNull(s.retrieveContentById(contentA.getId()));
        assertNotNull(s.retrieveContentById(orphan.getId()));
        assertNotNull(s.findOne(Document.class, "where guid = :a", DMSSession.params("a", docB.getGuid())));
        // and the cache path
        DMSSession cached = open(true);
        assertNotNull(cached.getObjectFromGuid(docB.getGuid()));
        assertNotNull(cached.getObjectFromGuid(docB.getGuid()));
    }

    @Test
    void setUserStillWorksAndBuildsAPrincipalWithTheRealm() {
        DMSSession s = open(false);
        s.setUser("alice", "alice", "r1", DMSRealmSecurityModel.me);
        assertEquals("r1", s.getRealm());
        assertEquals("alice", s.getPrincipal().userName());
        assertNotNull(s.getObjectFromGuid(docA.getGuid()));
        assertNull(s.getObjectFromGuid(docB.getGuid()));
        DMSSession t = open(false);
        t.setUser("x", "x", "", DMSRealmSecurityModel.me);
        assertNull(t.getRealm());
        assertNull(t.getObjectFromGuid(docA.getGuid()));
        assertNotNull(t.getObjectFromGuid(docN.getGuid()));
    }
}
