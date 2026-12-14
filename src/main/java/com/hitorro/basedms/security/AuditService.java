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

import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.queue.AuditQueue;
import com.hitorro.basedms.session.DMSSession;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes {@link AuditEvent}s. {@link #record} adds the event to the session's own Hibernate session, so it is written
 * in the same transaction as the change it describes and is rolled back with it. Read-content events go to the {@link
 * AuditQueue} instead, so a download does not wait for a database write.
 */
public final class AuditService {
    /** Permission a principal needs, besides BROWSE on the object, to list its audit trail. */
    public static final String ViewAuditPermission = "view_audit";

    private AuditService() {
    }

    /** Build an event for an object as the session's principal sees the change. */
    public static AuditEvent event(DMSSession session, String action, VersionableObject o, Map<String, ?> details) {
        return new AuditEvent(new Date(), session.getUser(), action,
                o == null ? null : o.getGuid(), o == null ? null : o.getCanonicalGuid(),
                o == null ? null : o.getVersionLabel(), json(details), session.getClientIp());
    }

    /** Record in the transaction of the session. */
    public static void record(DMSSession session, String action, VersionableObject o, Map<String, ?> details) {
        session.persistSupport(event(session, action, o, details));
    }

    /** Record a content read through the queue (no write on the caller's thread unless the queue is full). */
    public static void recordRead(DMSSession session, VersionableObject o, Map<String, ?> details) {
        AuditQueue.get().submit(event(session, AuditEvent.ReadContent, o, details));
    }

    /** The events of an object (by guid), oldest first. The caller checks the permission, see DMSSession#listAudit. */
    public static List<AuditEvent> list(DMSSession session, String objectGuid) {
        return session.createUnsecuredQuery("from AuditEvent e where e.objectGuid = :g order by e.time, e.id", AuditEvent.class)
                .setParameter("g", objectGuid).list();
    }

    /** A flat JSON object from a map of strings, numbers, booleans and lists of them; null for no details. */
    public static String json(Map<String, ?> details) {
        if (details == null || details.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, ?> e : new LinkedHashMap<String, Object>(details).entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(escape(e.getKey())).append("\":");
            value(sb, e.getValue());
        }
        String s = sb.append('}').toString();
        return s.length() > 4000 ? s.substring(0, 3990) + "...\"}" : s;
    }

    private static void value(StringBuilder sb, Object v) {
        if (v == null) {
            sb.append("null");
        } else if (v instanceof Number || v instanceof Boolean) {
            sb.append(v);
        } else if (v instanceof Iterable<?> it) {
            sb.append('[');
            boolean first = true;
            for (Object x : it) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                value(sb, x);
            }
            sb.append(']');
        } else {
            sb.append('"').append(escape(String.valueOf(v))).append('"');
        }
    }

    private static String escape(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
