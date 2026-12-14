package com.hitorro.basedms.session;

/** Test helper: opens a system session without the caller check (tests live in another code source). */
public final class SystemSessions {
    private SystemSessions() {}

    public static DMSSession open() {
        return ((DMSSessionFactory) com.hitorro.util.typesystem.BaseSessionFactory.getFactory()).systemSession();
    }
}
