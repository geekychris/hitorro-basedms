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

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.ExtendedPermit;
import com.hitorro.base.objects.Lifecycle;
import com.hitorro.base.objects.LifecycleState;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.security.AclService;
import com.hitorro.basedms.security.AuditService;
import com.hitorro.basedms.security.LabelService;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.util.core.opers.HTPredicate;
import com.hitorro.util.statemachine.DirectedEdge;
import com.hitorro.util.statemachine.State;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lifecycles: an object follows a {@link Lifecycle}; a promotion or demotion moves it between the states, sets the
 * label and the ACL of the state it enters, and is audited. It needs the EXECUTE_LIFECYCLE permit on the object (not
 * VERSION or CHANGE_PERMISSION: the permit is the grant, and the label and the ACL are what the state is for).
 *
 * <p>The legal moves are a {@code com.hitorro.util.statemachine.State} graph built from the persisted states and their
 * {@code allowedNext} (cached per lifecycle, rebuilt when {@link #save} changes it). Promoting also needs the entry
 * predicate of the target to hold; a demotion never does.
 */
public final class LifecycleService {
    private static final String ByName = "select l from Lifecycle l where l.name = :n";
    private static final String StatesOf = "select s from LifecycleState s where s.lifecycle = :l order by s.orderNo";

    private static final Map<Long, Map<String, State<Object>>> graphs = new ConcurrentHashMap<>();

    private LifecycleService() {
    }

    /** One state to save. */
    public record StateSpec(String name, int orderNo, String entryLabel, Acl acl, List<String> allowedNext, String entryPredicate) {
    }

    // ---------------------------------------------------------------- definitions

    public static Lifecycle find(DMSSession session, String name) {
        return session.withoutAccessFilter(() -> session.createUnsecuredQuery(ByName, Lifecycle.class).setParameter("n", name).uniqueResult());
    }

    /** The states of a lifecycle, lowest order first. */
    public static List<LifecycleState> states(DMSSession session, Lifecycle lifecycle) {
        return session.withoutAccessFilter(() -> session.createUnsecuredQuery(StatesOf, LifecycleState.class)
                .setParameter("l", lifecycle).list());
    }

    public static LifecycleState state(DMSSession session, Lifecycle lifecycle, String name) {
        for (LifecycleState s : states(session, lifecycle)) {
            if (s.getName().equals(name)) {
                return s;
            }
        }
        return null;
    }

    /** Create a lifecycle, or change the one with that name (states are added or updated by name, none is removed). */
    public static Lifecycle save(DMSSession session, String name, String appliesTo, String description, List<StateSpec> specs) {
        if (session.isSecurityOn() && !session.getPrincipal().isAdmin() && !session.getPrincipal().isSystem()) {
            throw new AccessDeniedException("only administrators define lifecycles");
        }
        if (name == null || name.isBlank() || specs == null || specs.isEmpty()) {
            throw new IllegalArgumentException("a lifecycle needs a name and states");
        }
        Lifecycle lc = find(session, name);
        if (lc == null) {
            lc = new Lifecycle(name, appliesTo == null ? Lifecycle.AnyType : appliesTo, description);
            session.persistSupport(lc);
        } else {
            lc.setAppliesTo(appliesTo == null ? Lifecycle.AnyType : appliesTo);
            lc.setDescription(description);
        }
        Map<String, LifecycleState> existing = new HashMap<>();
        for (LifecycleState s : states(session, lc)) {
            existing.put(s.getName(), s);
        }
        List<String> names = new ArrayList<>();
        for (StateSpec sp : specs) {
            names.add(sp.name());
        }
        for (StateSpec sp : specs) {
            for (String n : sp.allowedNext() == null ? List.<String>of() : sp.allowedNext()) {
                if (!names.contains(n) && !existing.containsKey(n)) {
                    throw new IllegalArgumentException("state " + sp.name() + " allows an unknown next state " + n);
                }
            }
            if (sp.entryLabel() != null && (!LabelService.isValidName(sp.entryLabel()) || com.hitorro.base.objects.VersionLabel.isReserved(sp.entryLabel()))) {
                throw new IllegalArgumentException("not a label a state may set: " + sp.entryLabel());
            }
            if (sp.entryPredicate() != null) {
                LifecyclePredicates.create(sp.entryPredicate());   // fails for a name nobody registered
            }
            LifecycleState st = existing.get(sp.name());
            if (st == null) {
                st = new LifecycleState();
                st.setLifecycle(lc);
                st.setName(sp.name());
                session.persistSupport(st);
            }
            st.setOrderNo(sp.orderNo());
            st.setEntryLabel(sp.entryLabel());
            st.setAcl(sp.acl());
            st.setAllowedNext(sp.allowedNext() == null || sp.allowedNext().isEmpty() ? null : String.join(",", sp.allowedNext()));
            st.setEntryPredicate(sp.entryPredicate());
        }
        session.flushSupport();
        graphs.remove(lc.getId());
        return lc;
    }

    // ---------------------------------------------------------------- using

    /** Put an object under a lifecycle, in its first state. Needs EXECUTE_LIFECYCLE. */
    public static void attach(DMSSession session, VersionableObject object, Lifecycle lifecycle) {
        requireRunnable(session, object);
        String type = object.getClass().getSimpleName();
        if (!Lifecycle.AnyType.equals(lifecycle.getAppliesTo()) && !lifecycle.getAppliesTo().equals(type)) {
            throw new IllegalArgumentException("the lifecycle " + lifecycle.getName() + " applies to " + lifecycle.getAppliesTo() + ", not " + type);
        }
        if (object.getLifecycle() != null) {
            throw new IllegalStateException("the object has a lifecycle already");
        }
        session.allowOwnershipChange(object);
        object.setLifecycle(lifecycle);
        LifecycleState first = initial(session, lifecycle);
        object.setLifecycleState(first);
        enter(session, object, first);
        AuditService.record(session, AuditEvent.LifecycleAttach, object, Map.of("lifecycle", lifecycle.getName(), "state", first.getName()));
    }

    /** A new object or version that has a lifecycle and no state yet starts in the first state (called when it is persisted). */
    public static void enterInitialState(DMSSession session, VersionableObject vo) {
        Lifecycle lc = vo.getLifecycle();
        if (lc == null) {
            return;
        }
        session.allowOwnershipChange(vo);
        LifecycleState first = initial(session, lc);
        vo.setLifecycleState(first);
        enter(session, vo, first);
    }

    public static void promote(DMSSession session, VersionableObject object, String toState) {
        move(session, object, toState, true);
    }

    public static void demote(DMSSession session, VersionableObject object, String toState) {
        move(session, object, toState, false);
    }

    private static void move(DMSSession session, VersionableObject object, String toName, boolean promote) {
        requireRunnable(session, object);
        Lifecycle lc = object.getLifecycle();
        if (lc == null) {
            throw new IllegalStateException("the object has no lifecycle");
        }
        LifecycleState from = object.getLifecycleState() != null ? object.getLifecycleState() : initial(session, lc);
        LifecycleState to = state(session, lc, toName);
        if (to == null) {
            throw new IllegalArgumentException("the lifecycle " + lc.getName() + " has no state " + toName);
        }
        if (promote ? to.getOrderNo() <= from.getOrderNo() : to.getOrderNo() >= from.getOrderNo()) {
            throw new IllegalArgumentException((promote ? "a promotion goes to a later state: " : "a demotion goes to an earlier state: ")
                    + from.getName() + " -> " + to.getName());
        }
        Map<String, State<Object>> g = graph(session, lc);
        if (!from.allowedNames().contains(to.getName()) || !g.get(from.getName()).isStateTransitionLegal(g.get(to.getName()))) {
            throw new IllegalArgumentException("a move from " + from.getName() + " to " + to.getName() + " is not allowed");
        }
        if (promote && to.getEntryPredicate() != null) {
            HTPredicate<PredicateContext> p = LifecyclePredicates.create(to.getEntryPredicate());
            PredicateContext ctx = new PredicateContext(session, object, to);
            if (!p.test(ctx)) {
                throw new LifecycleBlockedException("cannot enter " + to.getName() + ": "
                        + (ctx.failures().isEmpty() ? "the entry criterion is not met" : String.join("; ", ctx.failures())));
            }
        }
        session.allowOwnershipChange(object);
        if (!promote && from.getEntryLabel() != null) {
            // leaving the state takes back the label it set: a demoted Draft must not still pass for Approved
            LabelService.removeInternal(session, object, from.getEntryLabel());
        }
        object.setLifecycleState(to);
        String label = enter(session, object, to);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("from", from.getName());
        d.put("to", to.getName());
        if (label != null) {
            d.put("label", label);
        }
        if (to.getAcl() != null) {
            d.put("acl", to.getAcl().getName());
        }
        AuditService.record(session, promote ? AuditEvent.LifecyclePromote : AuditEvent.LifecycleDemote, object, d);
    }

    /** What entering a state does: its label and its ACL. */
    private static String enter(DMSSession session, VersionableObject object, LifecycleState state) {
        if (state.getEntryLabel() != null) {
            LabelService.assignInternal(session, object, state.getEntryLabel());
        }
        if (state.getAcl() != null) {
            AclService.setAclInternal(session, object, state.getAcl());
        }
        return state.getEntryLabel();
    }

    private static void requireRunnable(DMSSession session, VersionableObject object) {
        session.requireLevel(object, AclLevel.BROWSE);
        if (!session.hasPermit(object, ExtendedPermit.EXECUTE_LIFECYCLE)) {
            throw new AccessDeniedException("the execute-lifecycle permit is required");
        }
    }

    private static LifecycleState initial(DMSSession session, Lifecycle lc) {
        List<LifecycleState> all = states(session, lc);
        if (all.isEmpty()) {
            throw new IllegalStateException("the lifecycle " + lc.getName() + " has no states");
        }
        return all.get(0);
    }

    /** The legal moves as a state graph of the state machine library. */
    private static Map<String, State<Object>> graph(DMSSession session, Lifecycle lc) {
        Map<String, State<Object>> g = graphs.get(lc.getId());
        if (g != null) {
            return g;
        }
        Map<String, State<Object>> built = new HashMap<>();
        List<LifecycleState> all = states(session, lc);
        for (LifecycleState s : all) {
            built.put(s.getName(), new State<>(s.getName(), (com.hitorro.util.statemachine.Group) null, s.getName(), s.getOrderNo(), null, 0, null, null));
        }
        for (LifecycleState s : all) {
            State<Object> from = built.get(s.getName());
            for (String n : s.allowedNames()) {
                State<Object> to = built.get(n);
                if (to != null) {
                    from.addStateTransition(new DirectedEdge(from, to, n, null, null, null));
                }
            }
        }
        graphs.put(lc.getId(), built);
        return built;
    }
}
