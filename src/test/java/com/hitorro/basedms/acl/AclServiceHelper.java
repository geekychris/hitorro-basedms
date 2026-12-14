package com.hitorro.basedms.acl;

import com.hitorro.base.objects.Acl;
import com.hitorro.basedms.session.DMSSession;

/** Loads an ACL in a session (the instance a test built was loaded in another one). */
final class AclServiceHelper {
    private AclServiceHelper() {
    }

    static Acl reload(DMSSession s, Acl acl) {
        return s.createUnsecuredQuery("from Acl a where a.id = :i", Acl.class).setParameter("i", acl.getId()).uniqueResult();
    }
}
