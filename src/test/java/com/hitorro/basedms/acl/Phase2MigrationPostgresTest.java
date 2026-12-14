package com.hitorro.basedms.acl;

import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.session.TestDatabases;
import com.hitorro.basedms.session.TestSessionFactory;
import com.hitorro.basedms.session.PostgresTestDatabase;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.extension.RegisterExtension;

/** Phase2MigrationTest on Postgres (TEST_DATABASE_URL or a container); skipped with neither. */
class Phase2MigrationPostgresTest extends Phase2MigrationTest {
    @RegisterExtension
    static final PostgresTestDatabase DB = TestDatabases.postgres();

    @Override
    protected SessionFactory openDatabase() {
        return TestSessionFactory.open(DB, SecurityTestSupport.allEntities());
    }
}
