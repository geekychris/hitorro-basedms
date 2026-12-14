/*
 * Copyright (c) 2006-2025 Chris Collins
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.hitorro.basedms.acl;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.BaseDMSService;
import com.hitorro.base.objects.Permission;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.User;
import com.hitorro.basedms.db.HibernateService;
import com.hitorro.basedms.db.Phase2Migration;
import com.hitorro.basedms.security.AclService;
import com.hitorro.basedms.session.DMSSession;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The migration on a fresh database the way HibernateService runs it at start-up: Hibernate is initialized (guids can
 * be made) but BaseDMSService is not yet, so the BeforePersist trigger does not run. The objects it creates must still
 * be valid root versions. H2 in MySQL mode here, PostgreSQL and MySQL in the subclasses.
 */
class Phase2MigrationAtStartupTest extends AclTestBase {
    private boolean hibernateWas;
    private boolean dmsWas;

    @Override
    protected SessionFactory openDatabase() {
        return SecurityTestSupport.configuration("jdbc:h2:mem:phase2startup;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "")
                .buildSessionFactory();
    }

    @BeforeEach
    void startingUp() {
        hibernateWas = HibernateService.s_isInitialized;
        dmsWas = BaseDMSService.s_initialized;
        HibernateService.s_isInitialized = true;
        BaseDMSService.s_initialized = false;
    }

    @AfterEach
    void startedUp() {
        HibernateService.s_isInitialized = hibernateWas;
        BaseDMSService.s_initialized = dmsWas;
    }

    @Test
    void theMigrationCreatesTheSystemObjectsOnAFreshDatabase() {
        assertDoesNotThrow(() -> new Phase2Migration().run());
        DMSSession s = system();
        assertNotNull(AclService.find(s, Acl.SystemDefault));
        assertNotNull(AclService.find(s, Acl.SystemUser));
        Permission p = s.createUnsecuredQuery("from Permission p where p.name = 'view_audit'", Permission.class).uniqueResult();
        assertNotNull(p);
        assertNotNull(p.getGuid());
        assertEquals(p.getGuid(), p.getCanonicalGuid(), "a new root is its own canonical version");
        assertDoesNotThrow(() -> new Phase2Migration().run(), "and the second run finds them");
    }

    @Test
    void aNewRootPersistedWithoutAGuidBecomesItsOwnCanonicalVersion() {
        DMSSession s = system();
        User u = new User();
        u.setName("fresh");
        s.persist(u);
        s.commit();
        User loaded = system().createUnsecuredQuery("from User u where u.name = 'fresh'", User.class).uniqueResult();
        assertNotNull(loaded.getGuid());
        assertEquals(loaded.getGuid(), loaded.getCanonicalGuid());
        assertEquals(loaded.getId(), loaded.getCanonical().getId());
    }
}
