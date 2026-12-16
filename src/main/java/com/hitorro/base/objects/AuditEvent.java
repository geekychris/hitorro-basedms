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
package com.hitorro.base.objects;

import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;

import java.util.Date;

/**
 * One append-only audit record. It has no setters: it is built, persisted once by {@code AuditService} and never
 * changed or removed (Hibernate {@code @Immutable}, the session refuses to update or delete it).
 */
@Entity
@Immutable
@Table(name = "audit_event", indexes = {
        @Index(name = "audit_event_object_idx", columnList = "objectGuid,event_time"),
        @Index(name = "audit_event_canonical_idx", columnList = "canonicalGuid")})
public class AuditEvent {
    /** The actions that are audited. */
    public static final String Create = "create", ReadContent = "read-content", Update = "update", Delete = "delete",
            NewVersion = "new-version", Checkout = "checkout", Checkin = "checkin", CancelCheckout = "cancel-checkout",
            BreakLock = "break-lock", LabelAssign = "label-assign", LabelRemove = "label-remove",
            AclChange = "acl-change", OwnerChange = "owner-change",
            Move = "move", Link = "link", Unlink = "unlink", Rename = "rename",
            RenditionReady = "rendition-ready", RenditionFailed = "rendition-failed",
            RenditionAttach = "rendition-attach", PrimaryReplace = "primary-replace", RenditionDelete = "rendition-delete",
            ContainmentAdd = "containment-add", ContainmentRemove = "containment-remove",
            ContainmentReorder = "containment-reorder", ContainmentRebind = "containment-rebind",
            AssemblySnapshot = "assembly-snapshot", AssemblyRender = "assembly-render", AssemblyUnfreeze = "assembly-unfreeze",
            LifecyclePromote = "lifecycle-promote", LifecycleDemote = "lifecycle-demote",
            LifecycleAttach = "lifecycle-attach", DeleteRefused = "delete-refused";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "event_time", nullable = false)
    @Temporal(TemporalType.TIMESTAMP)
    private Date time;

    @Column(name = "principal", length = 80)
    private String principal;

    @Column(name = "action", length = 32, nullable = false)
    private String action;

    @Column(name = "objectGuid", length = 255)
    private String objectGuid;

    @Column(name = "canonicalGuid", length = 255)
    private String canonicalGuid;

    @Column(name = "versionLabel", length = 80)
    private String versionLabel;

    @Column(name = "details", length = 4000)
    private String details;

    @Column(name = "clientIp", length = 64)
    private String clientIp;

    protected AuditEvent() {
    }

    public AuditEvent(Date time, String principal, String action, String objectGuid, String canonicalGuid,
                      String versionLabel, String details, String clientIp) {
        this.time = time;
        this.principal = principal;
        this.action = action;
        this.objectGuid = objectGuid;
        this.canonicalGuid = canonicalGuid;
        this.versionLabel = versionLabel;
        this.details = details;
        this.clientIp = clientIp;
    }

    public Long getId() {
        return id;
    }

    public Date getTime() {
        return time;
    }

    public String getPrincipal() {
        return principal;
    }

    public String getAction() {
        return action;
    }

    public String getObjectGuid() {
        return objectGuid;
    }

    public String getCanonicalGuid() {
        return canonicalGuid;
    }

    public String getVersionLabel() {
        return versionLabel;
    }

    public String getDetails() {
        return details;
    }

    public String getClientIp() {
        return clientIp;
    }
}
