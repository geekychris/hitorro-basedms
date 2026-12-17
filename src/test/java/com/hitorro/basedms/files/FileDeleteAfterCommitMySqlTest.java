package com.hitorro.basedms.files;

import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.session.TestDatabases;
import com.hitorro.basedms.session.TestSessionFactory;
import org.hibernate.SessionFactory;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** FileDeleteAfterCommitTest on MySQL in a container; skipped without Docker. */
@Testcontainers(disabledWithoutDocker = true)
class FileDeleteAfterCommitMySqlTest extends FileDeleteAfterCommitTest {
    @Container
    static final JdbcDatabaseContainer<?> DB = TestDatabases.mysql();

    @Override
    protected SessionFactory openDatabase() {
        return TestSessionFactory.open(DB, SecurityTestSupport.allEntities());
    }
}
