package com.hitorro.basedms.session;

import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.Store;
import com.hitorro.basedms.StoreUtil;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** HITORRO-84: Store writes through a DMSSession invalidate the JVM-wide store registry. */
@org.junit.jupiter.api.TestInstance(org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS)
class StoreCacheInvalidationTest {
    SessionFactory sf;
    SessionFactory previous;

    @BeforeAll
    void open() {
        SecurityTestSupport.registerTypes();
        com.hitorro.util.typesystem.BaseSessionFactory.setFactory(new DMSSessionFactory());
        sf = SecurityTestSupport.h2("storecacheinvalidation");
        previous = TestSessionFactory.useAsDefault(sf);
        StoreUtil.reset();
    }

    @AfterAll
    void close() {
        StoreUtil.reset();
        TestSessionFactory.useAsDefault(previous);
        sf.close();
    }

    private static Store store(String name, String path, boolean dflt) {
        Store s = new Store();
        s.setName(name);
        s.setStoreType("File");
        s.setRootPath(path);
        s.setDefaultStore(dflt);
        return s;
    }

    @Test
    void secondDefaultStoreVisibleWithoutRestart() {
        DMSSession s = TestSessionFactory.newSystemSession();
        s.persist(store("inva", "file:/tmp/inv-a", true));
        s.commit();
        s.close();
        assertEquals("inva", StoreUtil.getDefaultStore().getName());

        s = TestSessionFactory.newSystemSession();
        Store a = (Store) s.createQuery("from Store where name = 'inva'").list().get(0);
        a.setDefaultStore(false);
        s.update(a);
        s.persist(store("invb", "file:/tmp/inv-b", true));
        s.commit();
        s.close();

        assertEquals("invb", StoreUtil.getDefaultStore().getName());
        assertNotNull(StoreUtil.getStore("invb"));
    }

    @Test
    void updateAndDeleteOfStoreInvalidate() {
        DMSSession s = TestSessionFactory.newSystemSession();
        s.persist(store("invupd", "file:/tmp/inv-old", false));
        s.commit();
        s.close();
        assertFalse(StoreUtil.getStore("invupd").getIsPubliclyVisible());

        s = TestSessionFactory.newSystemSession();
        Store st = (Store) s.createQuery("from Store where name = 'invupd'").list().get(0);
        st.setIsPubliclyVisible(true);
        s.saveOrUpdate(st);
        s.commit();
        s.close();
        assertTrue(StoreUtil.getStore("invupd").getIsPubliclyVisible());

        s = TestSessionFactory.newSystemSession();
        st = (Store) s.createQuery("from Store where name = 'invupd'").list().get(0);
        s.delete(st);
        s.commit();
        s.close();
        assertNull(StoreUtil.getStore("invupd"));
    }

    @Test
    void nonStoreWritesDoNotReset() {
        StoreUtil.reset();
        Store before = StoreUtil.getDefaultStore();
        assertNotNull(before);
        DMSSession s = TestSessionFactory.newSystemSession();
        com.hitorro.base.objects.Content c = new com.hitorro.base.objects.Content();
        c.setGuid(java.util.UUID.randomUUID().toString());
        c.setOriginalFileName("x.txt");
        c.setStoreName("inva");
        s.persist(c);
        s.commit();
        s.close();
        assertSame(before, StoreUtil.getDefaultStore());
    }
}
