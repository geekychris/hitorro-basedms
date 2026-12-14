package com.hitorro.basedms.db;

import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.session.TestDatabases;
import com.hitorro.basedms.session.TestSessionFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.extension.RegisterExtension;
import com.hitorro.basedms.session.PostgresTestDatabase;

/** PasswordMigrationTest on PostgreSQL (TEST_DATABASE_URL or a container); skipped with neither. */
class PasswordMigrationPostgresTest extends PasswordMigrationTest {
    @RegisterExtension
    static final PostgresTestDatabase DB = TestDatabases.postgres();

    @Override
    protected SessionFactory openDatabase() {
        return TestSessionFactory.open(DB, SecurityTestSupport.allEntities());
    }
}
