package com.hitorro.basedms.queue;

import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.session.PostgresTestDatabase;
import com.hitorro.basedms.session.TestDatabases;
import com.hitorro.basedms.session.TestSessionFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.extension.RegisterExtension;

class QueueUtilActionCompletePostgresTest extends QueueUtilActionCompleteTest {
    @RegisterExtension
    static final PostgresTestDatabase DB = TestDatabases.postgres();

    @Override
    protected SessionFactory openDatabase() {
        return TestSessionFactory.open(DB, SecurityTestSupport.allEntities());
    }
}
