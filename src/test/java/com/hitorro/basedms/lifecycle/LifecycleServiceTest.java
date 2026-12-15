package com.hitorro.basedms.lifecycle;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclEntry;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.ExtendedPermit;
import com.hitorro.base.objects.Lifecycle;
import com.hitorro.base.objects.LifecycleState;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.containment.ContainmentTestBase;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.security.AclService;
import com.hitorro.basedms.security.AuditService;
import com.hitorro.basedms.security.LabelService;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LifecycleServiceTest extends ContainmentTestBase {

    @BeforeEach
    void seed() {
        DMSSession s = system();
        LifecycleSeeder.seed(s);
        s.commit();
    }

    @AfterEach
    void unregister() {
        LifecyclePredicates.unregister("always-no");
    }

    private void attach(String guid) {
        DMSSession s = system();
        LifecycleService.attach(s, (VersionableObject) s.getObjectFromGuid(guid), LifecycleService.find(s, LifecycleSeeder.DocumentApproval));
        s.commit();
    }

    private void promote(String guid, String to) {
        DMSSession s = system();
        LifecycleService.promote(s, (VersionableObject) s.getObjectFromGuid(guid), to);
        s.commit();
    }

    private void demote(String guid, String to) {
        DMSSession s = system();
        LifecycleService.demote(s, (VersionableObject) s.getObjectFromGuid(guid), to);
        s.commit();
    }

    private String state(String guid) {
        VersionableObject v = load(guid);
        return v.getLifecycleState() == null ? null : v.getLifecycleState().getName();
    }

    private List<String> labels(String guid) {
        DMSSession s = system();
        return LabelService.labelsOf(s, (VersionableObject) s.getObjectFromGuid(guid));
    }

    private String approved(String doc) {
        attach(doc);
        promote(doc, "Review");
        promote(doc, "Approved");
        return doc;
    }

    @Test
    void theSeedIsCreatedOnceWithFourStates() {
        DMSSession s = system();
        assertFalse(LifecycleSeeder.seed(s));
        s.commit();
        DMSSession r = system();
        assertEquals(1L, (long) r.createUnsecuredQuery("select count(l) from Lifecycle l where l.name = :n", Long.class)
                .setParameter("n", LifecycleSeeder.DocumentApproval).uniqueResult());
        Lifecycle lc = LifecycleService.find(r, LifecycleSeeder.DocumentApproval);
        List<LifecycleState> states = LifecycleService.states(r, lc);
        assertEquals(List.of("Draft", "Review", "Approved", "Published"), states.stream().map(LifecycleState::getName).toList());
        assertEquals("APPROVED", states.get(2).getEntryLabel());
    }

    @Test
    void promotingToApprovedSetsTheLabelAndMovesItOffTheEarlierVersion() throws Exception {
        String d1 = newRoot("Doc");
        approved(d1);
        assertEquals("Approved", state(d1));
        assertTrue(labels(d1).contains("APPROVED"));
        String d2 = newMinor(d1);
        assertEquals("Draft", state(d2), "a new version starts in the first state");
        assertEquals(load(d1).getLifecycle().getId(), load(d2).getLifecycle().getId());
        assertFalse(labels(d2).contains("APPROVED"), "and does not take over the label");
        assertTrue(labels(d1).contains("APPROVED"));
        promote(d2, "Review");
        promote(d2, "Approved");
        assertTrue(labels(d2).contains("APPROVED"));
        assertFalse(labels(d1).contains("APPROVED"), "the label moved");
        assertEquals(d2, labelled(d1, "APPROVED"));
    }

    @Test
    void demotingFromApprovedTakesTheLabelBack() {
        String d = approved(newRoot("Doc"));
        demote(d, "Review");
        assertEquals("Review", state(d));
        assertFalse(labels(d).contains("APPROVED"));
        // and a draft does not pass for approved to its parent
        assertNull(labelled(d, "APPROVED"));
    }

    @Test
    void theEventsCarryFromToAndLabel() {
        String d = approved(newRoot("Doc"));
        demote(d, "Review");
        DMSSession s = system();
        List<AuditEvent> events = AuditService.list(s, d);
        AuditEvent promoted = events.stream().filter(e -> e.getAction().equals(AuditEvent.LifecyclePromote)
                && e.getDetails().contains("Approved")).findFirst().orElseThrow();
        assertTrue(promoted.getDetails().contains("\"from\":\"Review\""), promoted.getDetails());
        assertTrue(promoted.getDetails().contains("\"label\":\"APPROVED\""), promoted.getDetails());
        AuditEvent demoted = events.stream().filter(e -> e.getAction().equals(AuditEvent.LifecycleDemote)).findFirst().orElseThrow();
        assertTrue(demoted.getDetails().contains("\"to\":\"Review\""));
        assertTrue(events.stream().anyMatch(e -> e.getAction().equals(AuditEvent.LifecycleAttach)));
    }

    @Test
    void illegalMovesAreRefused() {
        String d = newRoot("Doc");
        attach(d);
        DMSSession s = system();
        VersionableObject v = (VersionableObject) s.getObjectFromGuid(d);
        assertThrows(IllegalArgumentException.class, () -> LifecycleService.promote(s, v, "Published"));
        assertThrows(IllegalArgumentException.class, () -> LifecycleService.promote(s, v, "Draft"), "a promotion goes up");
        assertThrows(IllegalArgumentException.class, () -> LifecycleService.promote(s, v, "Nonsense"));
        assertThrows(IllegalArgumentException.class, () -> LifecycleService.demote(s, v, "Review"), "a demotion goes down");
        s.rollback();
        promote(d, "Review");
        assertThrows(IllegalArgumentException.class, () -> demote(d, "Review"));
        assertEquals("Review", state(d));
    }

    private Acl aclWith(String name, AclLevel level, ExtendedPermit... permits) {
        DMSSession s = system();
        Acl a = AclService.create(s, name + "-" + UUID.randomUUID(), null, false, List.of(new AclService.EntrySpec(
                AclEntry.AccessorType.of("world"), null, level,
                permits.length == 0 ? EnumSet.noneOf(ExtendedPermit.class) : EnumSet.copyOf(List.of(permits)))));
        s.commit();
        return a;
    }

    @Test
    void writeOrVersionWithoutTheExecuteLifecyclePermitIsRefused() {
        Acl none = aclWith("write", AclLevel.WRITE);
        Acl permit = aclWith("exec", AclLevel.READ, ExtendedPermit.EXECUTE_LIFECYCLE);
        String plain = doc("Plain", "r1", none, "carol").getGuid();
        String allowed = doc("Allowed", "r1", permit, "carol").getGuid();
        DMSSession a = as(ALICE);
        assertThrows(AccessDeniedException.class, () -> LifecycleService.attach(a, (VersionableObject) a.getObjectFromGuid(plain),
                LifecycleService.find(a, LifecycleSeeder.DocumentApproval)));
        // the permit alone is enough: no VERSION, no CHANGE_PERMISSION
        DMSSession b = as(ALICE);
        LifecycleService.attach(b, (VersionableObject) b.getObjectFromGuid(allowed), LifecycleService.find(b, LifecycleSeeder.DocumentApproval));
        LifecycleService.promote(b, (VersionableObject) b.getObjectFromGuid(allowed), "Review");
        LifecycleService.promote(b, (VersionableObject) b.getObjectFromGuid(allowed), "Approved");
        b.commit();
        assertEquals("Approved", state(allowed));
        assertTrue(labels(allowed).contains("APPROVED"));
        // without the permit a promotion is refused even for someone who may write
        attach(plain);
        DMSSession c = as(ALICE);
        assertThrows(AccessDeniedException.class, () -> LifecycleService.promote(c, (VersionableObject) c.getObjectFromGuid(plain), "Review"));
    }

    @Test
    void enteringAStateAppliesItsAcl() {
        Acl locked = aclWith("locked", AclLevel.READ);
        DMSSession s = system();
        LifecycleService.save(s, "With Acl " + UUID.randomUUID(), "*", null, List.of(
                new LifecycleService.StateSpec("Open", 1, null, null, List.of("Locked"), null),
                new LifecycleService.StateSpec("Locked", 2, "FROZEN", AclService.findById(s, locked.getId()), List.of("Open"), null)));
        s.commit();
        String d = newRoot("Doc");
        DMSSession a = system();
        Lifecycle lc = a.createUnsecuredQuery("select l from Lifecycle l where l.name like :n", Lifecycle.class).setParameter("n", "With Acl %")
                .setMaxResults(1).uniqueResult();
        LifecycleService.attach(a, (VersionableObject) a.getObjectFromGuid(d), lc);
        LifecycleService.promote(a, (VersionableObject) a.getObjectFromGuid(d), "Locked");
        a.commit();
        assertEquals(locked.getId(), load(d).getAcl().getId());
        assertTrue(labels(d).contains("FROZEN"));
        DMSSession r = system();
        assertTrue(AuditService.list(r, d).stream().anyMatch(e -> e.getAction().equals(AuditEvent.LifecyclePromote) && e.getDetails().contains("acl")));
    }

    @Test
    void theChildrenPredicateBlocksUntilEveryChildCarriesTheLabel() throws Exception {
        String parent = newRoot("Parent");
        String early = newRoot("Early");
        String viaLabel = newRoot("ViaLabel");
        String late = newRoot("Late");
        String earlyB = newMinor(early);
        String viaLabelB = newMinor(viaLabel);
        label(viaLabel, "REL");
        add(parent, early, com.hitorro.basedms.containment.Position.last(), "version", early);
        add(parent, viaLabel, com.hitorro.basedms.containment.Position.last(), "label", "REL");
        add(parent, late);
        attach(parent);
        promote(parent, "Review");
        LifecycleBlockedException e = assertThrows(LifecycleBlockedException.class, () -> promote(parent, "Approved"));
        assertTrue(e.getMessage().contains("3 of 3"), e.getMessage());
        assertEquals("Review", state(parent));
        label(early, "APPROVED");        // the fixed version has it: the row is covered although CURRENT is another one
        assertTrue(assertThrows(LifecycleBlockedException.class, () -> promote(parent, "Approved")).getMessage().contains("2 of 3"));
        label(viaLabel, "APPROVED");     // the labelled version has it
        assertTrue(assertThrows(LifecycleBlockedException.class, () -> promote(parent, "Approved")).getMessage().contains("1 of 3"));
        label(late, "APPROVED");         // CURRENT of the late child has it
        promote(parent, "Approved");
        assertEquals("Approved", state(parent));
        assertNotNull(earlyB);
        assertNotNull(viaLabelB);
    }

    @Test
    void theMessageNamesOnlyChildrenThePromoterMayBrowse() {
        Acl exec = aclWith("exec", AclLevel.READ, ExtendedPermit.EXECUTE_LIFECYCLE);
        Acl open = aclWith("open", AclLevel.READ);
        Acl shut = aclWith("shut", AclLevel.NONE);
        Document parent = doc("Parent", "r1", exec, "carol");
        Document seen = doc("Visible Child", "r1", open, "carol");
        Document unseen = doc("Hidden Child", "r1", shut, "carol");
        DMSSession sys = system();
        com.hitorro.basedms.containment.ContainmentService.addChild(sys, (VersionableObject) sys.getObjectFromGuid(parent.getGuid()),
                (VersionableObject) sys.getObjectFromGuid(seen.getGuid()), com.hitorro.basedms.containment.Position.last(),
                com.hitorro.basedms.containment.Binding.late().named("Visible Child"));
        com.hitorro.basedms.containment.ContainmentService.addChild(sys, (VersionableObject) sys.getObjectFromGuid(parent.getGuid()),
                (VersionableObject) sys.getObjectFromGuid(unseen.getGuid()), com.hitorro.basedms.containment.Position.last(),
                com.hitorro.basedms.containment.Binding.late().named("Hidden Child"));
        sys.commit();
        attach(parent.getGuid());
        promote(parent.getGuid(), "Review");
        DMSSession alice = as(ALICE);
        LifecycleBlockedException e = assertThrows(LifecycleBlockedException.class,
                () -> LifecycleService.promote(alice, (VersionableObject) alice.getObjectFromGuid(parent.getGuid()), "Approved"));
        assertTrue(e.getMessage().contains("2 of 2"), e.getMessage());
        assertTrue(e.getMessage().contains("Visible Child"));
        assertFalse(e.getMessage().contains("Hidden Child"), e.getMessage());
    }

    @Test
    void aCustomPredicateIsCalled() {
        LifecyclePredicates.register("always-no", arg -> ctx -> {
            ctx.fail("nope: " + arg);
            return false;
        });
        DMSSession s = system();
        String name = "Custom " + UUID.randomUUID();
        LifecycleService.save(s, name, "*", null, List.of(
                new LifecycleService.StateSpec("A", 1, null, null, List.of("B"), null),
                new LifecycleService.StateSpec("B", 2, null, null, List.of("A"), "always-no:because")));
        s.commit();
        String d = newRoot("Doc");
        DMSSession a = system();
        LifecycleService.attach(a, (VersionableObject) a.getObjectFromGuid(d), LifecycleService.find(a, name));
        a.commit();
        LifecycleBlockedException e = assertThrows(LifecycleBlockedException.class, () -> promote(d, "B"));
        assertTrue(e.getMessage().contains("nope: because"), e.getMessage());
        // a state that names a predicate nobody registered cannot be saved
        DMSSession b = system();
        assertThrows(IllegalStateException.class, () -> LifecycleService.save(b, "Bad " + UUID.randomUUID(), "*", null, List.of(
                new LifecycleService.StateSpec("A", 1, null, null, List.of(), "no-such-predicate"))));
    }

    @Test
    void aLifecycleThatAppliesToAnotherTypeIsRefused() {
        DMSSession s = system();
        String name = "FoldersOnly " + UUID.randomUUID();
        LifecycleService.save(s, name, "Folder", null, List.of(new LifecycleService.StateSpec("A", 1, null, null, List.of(), null)));
        s.commit();
        String d = newRoot("Doc");
        DMSSession a = system();
        assertThrows(IllegalArgumentException.class,
                () -> LifecycleService.attach(a, (VersionableObject) a.getObjectFromGuid(d), LifecycleService.find(a, name)));
        assertNull(a.createUnsecuredQuery("select v.lifecycle from VersionableObject v where v.guid = :g", Lifecycle.class)
                .setParameter("g", d).uniqueResult());
    }

    @Test
    void anObjectWithoutALifecycleCannotBePromoted() {
        String d = newRoot("Doc");
        DMSSession s = system();
        assertThrows(IllegalStateException.class, () -> LifecycleService.promote(s, (VersionableObject) s.getObjectFromGuid(d), "Review"));
    }
}
