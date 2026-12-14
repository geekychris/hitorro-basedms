package com.hitorro.base.objects;

import com.hitorro.basedms.session.TestDatabases;
import com.hitorro.basedms.session.TestSessionFactory;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.extension.RegisterExtension;
import com.hitorro.basedms.session.PostgresTestDatabase;

/** DmsSchemaTest on PostgreSQL (postgres:17) (TEST_DATABASE_URL or a container); skipped with neither. */
class DmsSchemaPostgresTest extends DmsSchemaTest {

    @RegisterExtension
    static final PostgresTestDatabase DB = TestDatabases.postgres();

    @Override
    protected SessionFactory openDatabase() {
        return TestSessionFactory.open(DB, ALL_ENTITIES);
    }

    @Override
    protected Configuration validatingConfiguration() {
        return TestSessionFactory.configuration(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword(), ALL_ENTITIES);
    }
}
