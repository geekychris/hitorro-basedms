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
 * One state of a {@link Lifecycle}. {@code orderNo} orders the states (promote goes up, demote down). On entry the
 * {@code entryLabel} is put on the version and {@code acl} (when set) becomes its ACL. {@code allowedNext} is a comma
 * separated list of state names that may follow this one; {@code entryPredicate} is {@code name[:argument]}, looked up
 * in the predicate registry, and is checked when the state is entered by a promotion.
 */
@Entity
@Table(name = "lifecycle_state",
        uniqueConstraints = @UniqueConstraint(name = "lifecycle_state_name_uq", columnNames = {"lifecycle_id", "name"}),
        indexes = @Index(name = "lifecycle_state_lifecycle_idx", columnList = "lifecycle_id"))
public class LifecycleState {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "lifecycle_id", nullable = false)
    private Lifecycle lifecycle;

    @Column(name = "name", length = 80, nullable = false)
    private String name;

    @Column(name = "orderNo", nullable = false)
    private int orderNo;

    @Column(name = "entryLabel", length = 80)
    private String entryLabel;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "acl_id")
    private Acl acl;

    @Column(name = "allowedNext", length = 1000)
    private String allowedNext;

    @Column(name = "entryPredicate", length = 255)
    private String entryPredicate;

    public LifecycleState() {
    }

    public Long getId() {
        return id;
    }

    public Lifecycle getLifecycle() {
        return lifecycle;
    }

    public void setLifecycle(Lifecycle lifecycle) {
        this.lifecycle = lifecycle;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public int getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(int orderNo) {
        this.orderNo = orderNo;
    }

    public String getEntryLabel() {
        return entryLabel;
    }

    public void setEntryLabel(String entryLabel) {
        this.entryLabel = entryLabel;
    }

    public Acl getAcl() {
        return acl;
    }

    public void setAcl(Acl acl) {
        this.acl = acl;
    }

    public String getAllowedNext() {
        return allowedNext;
    }

    public void setAllowedNext(String allowedNext) {
        this.allowedNext = allowedNext;
    }

    public String getEntryPredicate() {
        return entryPredicate;
    }

    public void setEntryPredicate(String entryPredicate) {
        this.entryPredicate = entryPredicate;
    }

    /** The names in {@code allowedNext}. */
    public List<String> allowedNames() {
        List<String> out = new ArrayList<>();
        if (allowedNext != null) {
            for (String s : allowedNext.split(",")) {
                if (!s.isBlank()) {
                    out.add(s.strip());
                }
            }
        }
        return out;
    }
}
