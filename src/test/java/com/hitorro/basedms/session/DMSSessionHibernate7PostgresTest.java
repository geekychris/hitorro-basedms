package com.hitorro.basedms.session;

import org.hibernate.SessionFactory;
import org.junit.jupiter.api.extension.RegisterExtension;

/** DMSSessionHibernate7Test on PostgreSQL (postgres:17) (TEST_DATABASE_URL or a container); skipped with neither. */
class DMSSessionHibernate7PostgresTest extends DMSSessionHibernate7Test {

    @RegisterExtension
    static final PostgresTestDatabase DB = TestDatabases.postgres();

    @Override
    protected SessionFactory openDatabase() {
        return TestSessionFactory.open(DB);
    }

    @Override
    protected void closeDatabase(SessionFactory sf) {
        sf.close();
    }
}
