package com.hitorro.basedms.containment;

import com.hitorro.base.objects.Containment;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.acl.AclTestBase;
import com.hitorro.basedms.security.LabelService;
import com.hitorro.basedms.session.DMSSession;
import org.hibernate.Hibernate;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Helpers for the virtual document tests: one system session per step, objects named by guid. */
public abstract class ContainmentTestBase extends AclTestBase {

    protected Containment add(String parentGuid, String childGuid) {
        return add(parentGuid, childGuid, Position.last(), "late", null);
    }

    protected Containment add(String parentGuid, String childGuid, Position pos) {
        return add(parentGuid, childGuid, pos, "late", null);
    }

    protected Containment addLabel(String parentGuid, String childGuid, String label) {
        return add(parentGuid, childGuid, Position.last(), "label", label);
    }

    /** Early bound to the version with that guid. */
    protected Containment addBound(String parentGuid, String childGuid, String versionGuid) {
        return add(parentGuid, childGuid, Position.last(), "version", versionGuid);
    }

    protected Containment add(String parentGuid, String childGuid, Position pos, String kind, String arg) {
        DMSSession s = system();
        try {
            Containment c = addIn(s, parentGuid, childGuid, pos, kind, arg);
            s.commit();
            return c;
        } catch (RuntimeException e) {
            s.rollback();   // the row lock on the parent goes with the transaction
            throw e;
        }
    }

    protected Containment addIn(DMSSession s, String parentGuid, String childGuid, Position pos, String kind, String arg) {
        VersionableObject parent = (VersionableObject) s.getObjectFromGuid(parentGuid);
        VersionableObject child = (VersionableObject) s.getObjectFromGuid(childGuid);
        Binding b = switch (kind) {
            case "label" -> Binding.label(arg);
            case "version" -> Binding.version((VersionableObject) s.getObjectFromGuid(arg));
            default -> Binding.late();
        };
        return ContainmentService.addChild(s, parent, child, pos, b);
    }

    protected void label(String versionGuid, String label) {
        DMSSession s = system();
        LabelService.assignLabel(s, (VersionableObject) s.getObjectFromGuid(versionGuid), label);
        s.commit();
    }

    protected Node resolve(String rootGuid, String label, int depth) {
        DMSSession s = system();
        return StructureResolver.resolve(s, (VersionableObject) s.getObjectFromGuid(rootGuid), label, depth);
    }

    /** Rows of a version in order, read as the system. */
    protected List<Containment> rows(String parentGuid) {
        DMSSession s = system();
        List<Containment> l = ContainmentService.rows(s, (VersionableObject) s.getObjectFromGuid(parentGuid));
        l.forEach(c -> Hibernate.initialize(c.getBoundVersion()));
        return l;
    }

    protected List<Integer> orders(String parentGuid) {
        return rows(parentGuid).stream().map(Containment::getOrderNo).collect(Collectors.toList());
    }

    protected List<String> childGuids(String parentGuid) {
        return rows(parentGuid).stream().map(Containment::getChildCanonicalGuid).collect(Collectors.toList());
    }

    protected static String title(Node n) {
        if (n.version() == null) {
            return n.state() == Node.State.HIDDEN ? "#" : "?";
        }
        VersionableObject v = (VersionableObject) Hibernate.unproxy(n.version());
        return v instanceof Document d ? d.getTitle() : v.getGuid();
    }

    /** {@code Book(Ch1(S11,S12),Ch2)}; # is a hidden node, ? an unresolved one. */
    protected static String shape(Node n) {
        String t = n.path().isEmpty() || n.state() == Node.State.RESOLVED ? title(n) : (n.state() == Node.State.HIDDEN ? "#" : "?");
        if (n.children().isEmpty()) {
            return t;
        }
        return t + "(" + n.children().stream().map(ContainmentTestBase::shape).collect(Collectors.joining(",")) + ")";
    }

    /** The guid of the version a path resolved to. */
    protected static String versionAt(Node root, String path) {
        for (Node n : root.flatten()) {
            if (n.path().equals(path)) {
                return n.version() == null ? null : n.version().getGuid();
            }
        }
        throw new AssertionError("no node at " + path + " in " + root.flatten().stream().map(Node::path).toList());
    }

    protected static Node nodeAt(Node root, String path) {
        return root.flatten().stream().filter(n -> n.path().equals(path)).findFirst()
                .orElseThrow(() -> new AssertionError("no node at " + path));
    }

    /** The fixture of the book tests. */
    protected static final class Book {
        public String book, ch1, ch2, s11, s12, s21, s22;

        public List<String> all() {
            return new ArrayList<>(List.of(book, ch1, ch2, s11, s12, s21, s22));
        }
    }

    /** Book -> Ch1 (S11, S12), Ch2 (S21, S22), all late bound, every document one version. */
    protected Book book() {
        Book b = new Book();
        b.book = newRoot("Book");
        b.ch1 = newRoot("Ch1");
        b.ch2 = newRoot("Ch2");
        b.s11 = newRoot("S11");
        b.s12 = newRoot("S12");
        b.s21 = newRoot("S21");
        b.s22 = newRoot("S22");
        add(b.book, b.ch1);
        add(b.book, b.ch2);
        add(b.ch1, b.s11);
        add(b.ch1, b.s12);
        add(b.ch2, b.s21);
        add(b.ch2, b.s22);
        return b;
    }
}
