package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.session.PostgresTestDatabase;
import com.hitorro.basedms.session.TestDatabases;
import com.hitorro.basedms.session.TestSessionFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.extension.RegisterExtension;

class RenditionQueueCompletionPostgresTest extends RenditionQueueCompletionTest {
    @RegisterExtension
    static final PostgresTestDatabase DB = TestDatabases.postgres();

    @Override
    protected SessionFactory openDatabase() {
        return TestSessionFactory.open(DB, SecurityTestSupport.allEntities());
    }
}
