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

import java.util.ArrayList;
import java.util.List;

/**
 * Says which renditions an object gets, and when. A policy applies to objects of a type (the class name, subclasses
 * included; empty for any), optionally only under a folder path, optionally only to a source format. Its
 * {@link RenditionDescriptor}s say what to make. Policies are applied in priority order (lowest first); two policies
 * that ask for the same target make it once.
 */
@Entity
@Table(name = "rendition_policy", indexes = {@Index(name = "rendition_policy_name_uq", columnList = "name", unique = true)})
public class RenditionPolicy {
    /** When a policy runs: on the first version, on every new version (and the first), or only when asked for. */
    public enum Trigger {
        ON_CREATE, ON_CHECKIN, ON_DEMAND;

        public String external() {
            return name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        }
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "name", length = 100, nullable = false)
    private String name;

    /** Simple class name of the object type, e.g. {@code Document}; null or empty for any type. */
    @Column(name = "appliesToType", length = 255)
    private String appliesToType;

    /** A folder path; applies to objects whose primary folder is this folder or below it. */
    @Column(name = "appliesToFolderPath", length = 700)
    private String appliesToFolderPath;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "source_format_id")
    private Format sourceFormat;

    @ManyToMany(fetch = FetchType.EAGER)
    @JoinTable(name = "rendition_policy_descriptor", joinColumns = @JoinColumn(name = "policy_id"),
            inverseJoinColumns = @JoinColumn(name = "descriptor_id"))
    @OrderColumn(name = "position")
    private List<RenditionDescriptor> descriptors = new ArrayList<>();

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", length = 16, nullable = false)
    private Trigger trigger = Trigger.ON_CHECKIN;

    @Column(name = "priority", nullable = false)
    private int priority = 100;

    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;

    public RenditionPolicy() {
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getAppliesToType() {
        return appliesToType;
    }

    public void setAppliesToType(String appliesToType) {
        this.appliesToType = appliesToType;
    }

    public String getAppliesToFolderPath() {
        return appliesToFolderPath;
    }

    public void setAppliesToFolderPath(String appliesToFolderPath) {
        this.appliesToFolderPath = appliesToFolderPath;
    }

    public Format getSourceFormat() {
        return sourceFormat;
    }

    public void setSourceFormat(Format sourceFormat) {
        this.sourceFormat = sourceFormat;
    }

    public List<RenditionDescriptor> getDescriptors() {
        return descriptors;
    }

    public void setDescriptors(List<RenditionDescriptor> descriptors) {
        this.descriptors = descriptors;
    }

    public Trigger getTrigger() {
        return trigger;
    }

    public void setTrigger(Trigger trigger) {
        this.trigger = trigger;
    }

    public int getPriority() {
        return priority;
    }

    public void setPriority(int priority) {
        this.priority = priority;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
