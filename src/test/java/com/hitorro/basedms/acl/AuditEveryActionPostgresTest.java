package com.hitorro.basedms.acl;

import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.session.TestDatabases;
import com.hitorro.basedms.session.TestSessionFactory;
import com.hitorro.basedms.session.PostgresTestDatabase;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.extension.RegisterExtension;

/** AuditEveryActionTest on Postgres (TEST_DATABASE_URL or a container); skipped with neither. */
class AuditEveryActionPostgresTest extends AuditEveryActionTest {
    @RegisterExtension
    static final PostgresTestDatabase DB = TestDatabases.postgres();

    @Override
    protected SessionFactory openDatabase() {
        return TestSessionFactory.open(DB, SecurityTestSupport.allEntities());
    }
}
