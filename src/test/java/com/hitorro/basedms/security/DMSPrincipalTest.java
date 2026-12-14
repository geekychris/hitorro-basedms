package com.hitorro.basedms.security;

import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.TestSessionFactory;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DMSPrincipalTest {
    @Test
    void systemIsIdentityBased() {
        assertTrue(DMSPrincipal.SYSTEM.isSystem());
        assertTrue(DMSPrincipal.SYSTEM.isAdmin());
        assertFalse(DMSPrincipal.SYSTEM.isAnonymous());
        DMSPrincipal forged = new DMSPrincipal("system", "system", Set.of("admin"), null);
        assertEquals(DMSPrincipal.SYSTEM, forged, "records compare by value, which is why isSystem uses identity");
        assertFalse(forged.isSystem());
        assertFalse(DMSPrincipal.ANONYMOUS.isSystem());
    }

    @Test
    void setPrincipalRefusesSystem() {
        DMSSession s = TestSessionFactory.newSession(false);
        assertThrows(IllegalArgumentException.class, () -> s.setPrincipal(DMSPrincipal.SYSTEM));
        assertFalse(s.isSystemSession());
    }
}
