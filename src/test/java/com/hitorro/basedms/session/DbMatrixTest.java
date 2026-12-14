package com.hitorro.basedms.session;

import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.util.typesystem.BaseSessionFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;

/**
 * Base of the tests that run on the database matrix: H2 here (in memory), PostgreSQL and MySQL in the subclasses that
 * override {@link #openDatabase()} with a container (skipped without Docker). The whole entity model is created, the
 * TypeManager knows the types, and HibernateUtil's default factory is the database under test for the class.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class DbMatrixTest {
    protected SessionFactory sessionFactory;
    private SessionFactory previousDefault;

    /** The database under test: in-memory H2 unless a subclass supplies a container. */
    protected SessionFactory openDatabase() {
        return SecurityTestSupport.h2(getClass().getSimpleName().toLowerCase());
    }

    protected void closeDatabase(SessionFactory sf) {
        sf.close();
    }

    @BeforeAll
    void openMatrixDatabase() {
        SecurityTestSupport.registerTypes();
        BaseSessionFactory.setFactory(new DMSSessionFactory());
        sessionFactory = openDatabase();
        previousDefault = TestSessionFactory.useAsDefault(sessionFactory);
    }

    @AfterAll
    void closeMatrixDatabase() {
        TestSessionFactory.useAsDefault(previousDefault);
        closeDatabase(sessionFactory);
    }

    protected static DMSSession newSession() {
        return TestSessionFactory.newSession(false);
    }
}
