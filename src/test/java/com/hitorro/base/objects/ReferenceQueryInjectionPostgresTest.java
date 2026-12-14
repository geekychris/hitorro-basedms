package com.hitorro.base.objects;

import com.hitorro.basedms.session.TestDatabases;
import com.hitorro.basedms.session.TestSessionFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.extension.RegisterExtension;
import com.hitorro.basedms.session.PostgresTestDatabase;

/** ReferenceQueryInjectionTest on PostgreSQL (TEST_DATABASE_URL or a container); skipped with neither. */
class ReferenceQueryInjectionPostgresTest extends ReferenceQueryInjectionTest {
    @RegisterExtension
    static final PostgresTestDatabase DB = TestDatabases.postgres();

    @Override
    protected SessionFactory openDatabase() {
        return TestSessionFactory.open(DB, SecurityTestSupport.allEntities());
    }
}
