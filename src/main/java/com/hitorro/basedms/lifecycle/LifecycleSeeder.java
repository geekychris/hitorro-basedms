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
package com.hitorro.basedms.lifecycle;

import com.hitorro.base.objects.Lifecycle;
import com.hitorro.basedms.session.DMSSession;

import java.util.List;

/** Installs the ready-made lifecycle Draft, Review, Approved, Published. Idempotent: an existing one is left as it is. */
public final class LifecycleSeeder {
    public static final String DocumentApproval = "Document Approval";
    public static final String ApprovedLabel = "APPROVED";

    private LifecycleSeeder() {
    }

    /** Create the lifecycle when there is none of that name; true if it was created. */
    public static boolean seed(DMSSession session) {
        if (LifecycleService.find(session, DocumentApproval) != null) {
            return false;
        }
        LifecycleService.save(session, DocumentApproval, Lifecycle.AnyType,
                "Draft, review, approved (sets the APPROVED label) and published", List.of(
                        new LifecycleService.StateSpec("Draft", 10, null, null, List.of("Review"), null),
                        new LifecycleService.StateSpec("Review", 20, null, null, List.of("Approved", "Draft"), null),
                        new LifecycleService.StateSpec("Approved", 30, ApprovedLabel, null, List.of("Published", "Review"),
                                LifecyclePredicates.ChildrenLabelled + ":" + ApprovedLabel),
                        new LifecycleService.StateSpec("Published", 40, null, null, List.of("Approved"), null)));
        return true;
    }
}
