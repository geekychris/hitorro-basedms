package com.hitorro.basedms.session;

import com.hitorro.base.objects.SecurityTestSupport;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.extension.RegisterExtension;

/** FirstBootDefaultStoreTest on PostgreSQL (TEST_DATABASE_URL or a container); skipped with neither. */
class FirstBootDefaultStorePostgresTest extends FirstBootDefaultStoreTest {
    @RegisterExtension
    static final PostgresTestDatabase DB = TestDatabases.postgres();

    @Override
    protected SessionFactory openDatabase() {
        return TestSessionFactory.open(DB, SecurityTestSupport.allEntities());
    }
}
