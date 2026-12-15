package com.hitorro.basedms.session;

import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.Store;
import com.hitorro.basedms.StoreUtil;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * HITORRO-89: on the first boot of an empty database the store registry is read before the bootstrap creates the
 * default store. StoreUtil keeps that empty registry for the whole JVM, so every upload (which needs the default store)
 * is answered 503 until a restart.
 */
@org.junit.jupiter.api.TestInstance(org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS)
class FirstBootDefaultStoreTest {
    SessionFactory sf;
    SessionFactory previous;

    /** An empty in-memory H2 database; the PostgreSQL subclass overrides this. */
    protected SessionFactory openDatabase() {
        return SecurityTestSupport.h2("firstbootdefaultstore");
    }

    @BeforeAll
    void open() throws Exception {
        SecurityTestSupport.registerTypes();
        com.hitorro.util.typesystem.BaseSessionFactory.setFactory(new DMSSessionFactory());
        sf = openDatabase();
        previous = TestSessionFactory.useAsDefault(sf);
        resetStoreCache();
    }

    @AfterAll
    void close() throws Exception {
        resetStoreCache();
        TestSessionFactory.useAsDefault(previous);
        sf.close();
    }

    private static void resetStoreCache() throws Exception {
        java.lang.reflect.Field f = StoreUtil.class.getDeclaredField("s_storeCache");
        f.setAccessible(true);
        f.set(null, null);
    }

    @Test
    void firstBootOnEmptyDatabaseHasTheDefaultStoreAfterBootstrap(@TempDir Path dir) {
        // the registry is read first, on an empty database (a request or a startup hook asking for a store)
        StoreUtil.getDefaultStore();

        // then the bootstrap creates the default store
        DMSSession s = TestSessionFactory.newSystemSession();
        Store store = new Store();
        store.setName("local");
        store.setStoreType("File");
        store.setRootPath("file:" + dir);
        store.setDefaultStore(true);
        s.persist(store);
        s.commit();
        s.close();

        assertNotNull(StoreUtil.getDefaultStore(),
                "the default store the bootstrap created must be visible without a restart (uploads answer 503 otherwise)");
        assertNotNull(StoreUtil.getStore("local"), "the store registry must include the bootstrapped store");
    }
}
