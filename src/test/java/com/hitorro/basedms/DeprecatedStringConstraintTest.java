package com.hitorro.basedms;

import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.security.DMSPrincipal;
import com.hitorro.basedms.session.DMSRealmSecurityModel;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DbMatrixTest;
import com.hitorro.basedms.session.TestSessionFactory;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The deprecated string-constraint methods keep working, and keep honouring the session's security. */
@SuppressWarnings("deprecation")
class DeprecatedStringConstraintTest extends DbMatrixTest {
    @Test
    void stillWorkAndStillFiltered() {
        Document d = SecurityTestSupport.document("dep");
        DMSSession w = newSession();
        w.persist(d);
        w.commit();
        DMSSession s = TestSessionFactory.newSession(false);
        try {
            List<Object> l = new ArrayList<>();
            s.getObjects(Document.class, "where guid = :a", l, d.getGuid());
            assertEquals(1, l.size());
            assertNotNull(s.getObject(Document.class, "where guid = :a", d.getGuid()));
            assertNotNull(s.getSingleObject(Document.class, "where guid = :a", d.getGuid()));
            s.setSecurityModel(DMSRealmSecurityModel.me);
            s.setPrincipal(DMSPrincipal.ANONYMOUS);
            assertNull(s.getObject(Document.class, "where guid = :a", d.getGuid()));
            assertNull(s.getSingleObject(Document.class, "where guid = :a", d.getGuid()));
            s.setPrincipal(new DMSPrincipal("x", "x", Set.of(), "r1"));
            assertNotNull(s.getObject(Document.class, "where guid = :a", d.getGuid()));
        } finally {
            s.rollbackAndClose();
        }
    }
}
