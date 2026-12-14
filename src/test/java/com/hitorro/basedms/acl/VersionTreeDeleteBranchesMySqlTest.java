package com.hitorro.basedms.acl;

import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.session.TestDatabases;
import com.hitorro.basedms.session.TestSessionFactory;
import org.hibernate.SessionFactory;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** VersionTreeDeleteBranchesTest on MySQL in a container; skipped without Docker. */
@Testcontainers(disabledWithoutDocker = true)
class VersionTreeDeleteBranchesMySqlTest extends VersionTreeDeleteBranchesTest {
    @Container
    static final JdbcDatabaseContainer<?> DB = TestDatabases.mysql();

    @Override
    protected SessionFactory openDatabase() {
        return TestSessionFactory.open(DB, SecurityTestSupport.allEntities());
    }
}
