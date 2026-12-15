package com.hitorro.basedms.db;

import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.session.PostgresTestDatabase;
import com.hitorro.basedms.session.TestDatabases;
import com.hitorro.basedms.session.TestSessionFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.extension.RegisterExtension;

class Phase4SchemaPostgresTest extends Phase4SchemaTest {
    @RegisterExtension
    static final PostgresTestDatabase DB = TestDatabases.postgres();

    @Override
    protected SessionFactory openDatabase() {
        return TestSessionFactory.open(DB, SecurityTestSupport.allEntities());
    }

    @Override
    protected org.hibernate.cfg.Configuration configuration() {
        return TestSessionFactory.configuration(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword(), SecurityTestSupport.allEntities());
    }
}
