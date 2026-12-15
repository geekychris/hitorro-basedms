package com.hitorro.basedms.db;

import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.session.TestDatabases;
import com.hitorro.basedms.session.TestSessionFactory;
import org.hibernate.SessionFactory;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
class Phase4SchemaMySqlTest extends Phase4SchemaTest {
    @Container
    static final JdbcDatabaseContainer<?> DB = TestDatabases.mysql();

    @Override
    protected SessionFactory openDatabase() {
        return TestSessionFactory.open(DB, SecurityTestSupport.allEntities());
    }

    @Override
    protected org.hibernate.cfg.Configuration configuration() {
        return TestSessionFactory.configuration(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword(), SecurityTestSupport.allEntities());
    }
}
