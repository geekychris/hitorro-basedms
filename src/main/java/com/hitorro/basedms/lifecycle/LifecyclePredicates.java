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

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Containment;
import com.hitorro.base.objects.VersionLabel;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.containment.ContainmentService;
import com.hitorro.basedms.security.LabelService;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.util.core.opers.HTPredicate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * The entry criteria a lifecycle state can name ({@code entryPredicate} is {@code name} or {@code name:argument}).
 * {@link #register} is the plug-in point: the factory gets the argument and returns the predicate, which says why it is
 * false with {@link PredicateContext#fail}. Built in: {@code children-labelled:LABEL}.
 */
public final class LifecyclePredicates {
    public static final String ChildrenLabelled = "children-labelled";

    private static final Map<String, Function<String, HTPredicate<PredicateContext>>> registry = new ConcurrentHashMap<>();

    static {
        register(ChildrenLabelled, LifecyclePredicates::childrenLabelled);
    }

    private LifecyclePredicates() {
    }

    public static void register(String name, Function<String, HTPredicate<PredicateContext>> factory) {
        registry.put(name, factory);
    }

    public static void unregister(String name) {
        registry.remove(name);
    }

    /** The predicate of a {@code name[:argument]} spec; fails for a name nobody registered. */
    static HTPredicate<PredicateContext> create(String spec) {
        int i = spec.indexOf(':');
        String name = i < 0 ? spec : spec.substring(0, i);
        String arg = i < 0 ? null : spec.substring(i + 1);
        Function<String, HTPredicate<PredicateContext>> f = registry.get(name);
        if (f == null) {
            throw new IllegalStateException("the lifecycle names an entry criterion that is not registered: " + name);
        }
        return f.apply(arg);
    }

    /**
     * Every direct child of the object, resolved under CURRENT (a fixed version as bound, a labelled row by its label),
     * carries the label. The message counts the children that do not and names those the promoter may browse.
     */
    private static HTPredicate<PredicateContext> childrenLabelled(String label) {
        if (label == null || !LabelService.isValidName(label)) {
            throw new IllegalArgumentException("children-labelled needs a label: children-labelled:APPROVED");
        }
        return ctx -> {
            DMSSession s = ctx.session();
            List<Containment> rows = ContainmentService.rows(s, ctx.object());
            List<String> named = new ArrayList<>();
            int failing = 0;
            for (Containment c : rows) {
                VersionableObject v = c.getBoundVersion() != null ? c.getBoundVersion()
                        : LabelService.findByLabelInternal(s, c.getChildCanonicalGuid(),
                        c.getBindingLabel() != null ? c.getBindingLabel() : VersionLabel.Current);
                boolean ok = v != null && s.withoutAccessFilter(() -> LabelService.labelsOf(s, v)).contains(label);
                if (ok) {
                    continue;
                }
                failing++;
                VersionableObject head = v != null ? v : s.withoutAccessFilter(() -> LabelService.headInternal(s, c.getChildCanonicalGuid()));
                if (head != null && s.hasLevel(head, AclLevel.BROWSE)) {
                    named.add(c.getNodeName() != null ? c.getNodeName() : c.getChildCanonicalGuid());
                }
            }
            if (failing > 0) {
                ctx.fail(failing + " of " + rows.size() + " children do not carry " + label
                        + (named.isEmpty() ? "" : " (" + String.join(", ", named) + ")"));
            }
            return failing == 0;
        };
    }
}
