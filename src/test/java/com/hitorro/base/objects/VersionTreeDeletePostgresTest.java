package com.hitorro.base.objects;

import com.hitorro.basedms.session.TestDatabases;
import com.hitorro.basedms.session.TestSessionFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.extension.RegisterExtension;
import com.hitorro.basedms.session.PostgresTestDatabase;

/** VersionTreeDeleteTest on PostgreSQL (postgres:17) (TEST_DATABASE_URL or a container); skipped with neither. */
class VersionTreeDeletePostgresTest extends VersionTreeDeleteTest {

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
