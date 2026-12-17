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
package com.hitorro.basedms.security;

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.ObjectLockedException;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.SystemVersionException;
import com.hitorro.basedms.VersionTree;
import com.hitorro.basedms.session.DMSSession;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Check-out and check-in. The lock lives in three columns of the version (lockOwner, lockDate, lockMachine); only this
 * service changes them. Taking the lock is a single conditional update ({@code where lockOwner is null}), so of two
 * users racing for the same version exactly one wins.
 */
public final class CheckoutService {
    public enum Kind { MAJOR, MINOR, SAME }

    private CheckoutService() {
    }

    /**
     * Lock a version for editing. Needs VERSION; the version must be CURRENT or the head of a branch, and nobody
     * may hold the lock.
     *
     * @param machine where the work happens (free text, may be null)
     * @throws ObjectLockedException if the version is already checked out
     */
    public static void checkout(DMSSession session, VersionableObject version, String machine) {
        session.requireLevel(version, AclLevel.VERSION);
        boolean branchHead = version.getNextVersion() == null && !VersionTree.isMainLine(version);
        if (!branchHead && !LabelService.hasCurrent(session, version)) {
            throw new IllegalStateException("only the CURRENT version or the head of a branch can be checked out");
        }
        String me = lockName(session);
        Date now = new Date();
        int n = session.takeLock(version.getId(), me, now, machine);
        if (n == 0) {
            throw new ObjectLockedException(version.getGuid(), currentLockOwner(session, version));
        }
        version.applyLock(me, now, machine);
        session.markLockPersisted(version);
        session.searchDirty(version.getGuid());
        AuditService.record(session, AuditEvent.Checkout, version, machine == null ? null : Map.of("machine", machine));
    }

    /**
     * Finish an edit: create the new version (or change this one for SAME), move CURRENT to it and release the lock.
     *
     * @param newContent the new content, already stored; null leaves the content as it is
     * @param keepLock   keep the new version checked out
     * @return the version that holds the result (a new one for MAJOR and MINOR, the same one for SAME)
     */
    public static VersionableObject checkin(DMSSession session, VersionableObject version, Content newContent, Kind kind,
                                            boolean keepLock) throws SystemVersionException {
        return checkinWith(session, version, newContent == null ? null : target -> {
            replaceContent(target, newContent);
            return newContent;
        }, kind, keepLock);
    }

    /** Stores new content on the version that results from a check-in. */
    @FunctionalInterface
    public interface ContentWriter {
        /** Store the content on {@code target} (e.g. with {@code setContent}) and return the new Content row. */
        Content write(VersionableObject target) throws java.io.IOException, com.hitorro.util.io.StoreException;
    }

    /**
     * Like {@link #checkin(DMSSession, VersionableObject, Content, Kind, boolean)}, but the content is written onto the
     * version the check-in produces (so the version that was checked out is not touched). A file of the same name is
     * replaced, other files stay. Returns null content handling errors as {@link IllegalStateException}.
     */
    public static VersionableObject checkinWith(DMSSession session, VersionableObject version, ContentWriter writer, Kind kind,
                                            boolean keepLock) throws SystemVersionException {
        requireLockOwner(session, version);
        String me = lockName(session);
        Date lockDate = new Date();
        String machine = version.getLockMachine();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("kind", kind.name());
        details.put("keepLock", keepLock);
        details.put("from", version.getVersionLabel());
        VersionableObject result;
        try (var quiet = session.quietAudit()) {
            if (kind == Kind.SAME) {
                writeContent(session, version, writer);
                result = version;
            } else {
                result = kind == Kind.MAJOR ? version.createMajorVersion() : version.createMinorVersion();
                writeContent(session, result, writer);
                result.applyLock(null, null, null);
                if (result.getGuid() == null) {
                    // normally the BeforePersist trigger gives a new version its guid
                    result.setGuid(com.hitorro.base.typesystem.GuidBaseType.computeGuid(
                            com.hitorro.util.typesystem.TypeManager.getTypeManager().getTypeForClass(result.getClass())));
                }
                session.persist(result);   // copies acl and owner, moves CURRENT from the old version
            }
            release(session, version);
            if (keepLock) {
                lockTo(session, result, me, lockDate, machine);
            }
            if (kind == Kind.SAME) {
                session.update(result);
            }
        }
        AuditService.record(session, AuditEvent.Checkin, result, details);
        return result;
    }

    /** Give up the lock without changing anything. */
    public static void cancelCheckout(DMSSession session, VersionableObject version) {
        requireLockOwner(session, version);
        release(session, version);
        AuditService.record(session, AuditEvent.CancelCheckout, version, null);
    }

    /** Administrators remove someone else's lock. The previous owner is audited. */
    public static void breakLock(DMSSession session, VersionableObject version) {
        if (!session.getPrincipal().isAdmin()) {
            throw new com.hitorro.basedms.exceptions.AccessDeniedException("only administrators break a lock");
        }
        String owner = currentLockOwner(session, version);
        if (owner == null) {
            throw new IllegalStateException("the version is not checked out");
        }
        release(session, version);
        AuditService.record(session, AuditEvent.BreakLock, version, Map.of("previousOwner", owner));
    }

    // ------------------------------------------------------------------------------------------------

    public static String lockName(DMSSession session) {
        String u = session.getPrincipal().userName();
        return u != null ? u : session.getUser();
    }

    private static String currentLockOwner(DMSSession session, VersionableObject version) {
        return session.createUnsecuredQuery("select v.lockOwner from VersionableObject v where v.id = :id", String.class)
                .setParameter("id", version.getId()).uniqueResult();
    }

    private static void requireLockOwner(DMSSession session, VersionableObject version) {
        String owner = currentLockOwner(session, version);
        if (owner == null) {
            throw new IllegalStateException("the version is not checked out");
        }
        if (!owner.equals(lockName(session)) && !session.getPrincipal().isSystem()) {
            throw new ObjectLockedException(version.getGuid(), owner);
        }
    }

    private static void release(DMSSession session, VersionableObject version) {
        session.setLock(version.getId(), null, null, null);
        version.applyLock(null, null, null);
        session.markLockPersisted(version);
        session.searchDirty(version.getGuid());
    }

    private static void lockTo(DMSSession session, VersionableObject version, String owner, Date date, String machine) {
        session.setLock(version.getId(), owner, date, machine);
        version.applyLock(owner, date, machine);
        session.markLockPersisted(version);
        session.searchDirty(version.getGuid());
    }

    private static void writeContent(DMSSession session, VersionableObject target, ContentWriter writer) {
        if (writer == null) {
            return;
        }
        try {
            Content c = writer.write(target);
            if (c == null) {
                throw new IllegalStateException("No content store is available");
            }
            session.persist(c);
        } catch (java.io.IOException | com.hitorro.util.io.StoreException e) {
            throw new IllegalStateException("The content could not be stored: " + e.getMessage(), e);
        }
    }

    private static void replaceContent(VersionableObject v, Content newContent) {
        for (Content c : new java.util.ArrayList<>(v.getContents())) {
            c.decrementRefCount();
            v.getContents().remove(c);
        }
        newContent.incrementRefCount();
        v.getContents().add(newContent);
    }
}
