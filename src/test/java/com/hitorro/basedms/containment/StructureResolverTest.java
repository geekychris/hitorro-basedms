package com.hitorro.basedms.containment;

import com.hitorro.base.objects.Containment;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.session.DMSSession;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StructureResolverTest extends ContainmentTestBase {

    @Test
    void resolvesAThreeLevelDocumentUnderCurrent() throws Exception {
        Book b = book();
        Node t = resolve(b.book, null, 10);
        assertEquals("Book(Ch1(S11,S12),Ch2(S21,S22))", shape(t));
        assertEquals(b.s11, versionAt(t, "/1000/1000"));
        assertEquals(b.s22, versionAt(t, "/2000/2000"));
        // children change: CURRENT moves, the result follows
        String s11b = newMinor(b.s11);
        String ch2b = newMinor(b.ch2);
        Node t2 = resolve(b.book, null, 10);
        assertEquals(s11b, versionAt(t2, "/1000/1000"));
        assertEquals(ch2b, versionAt(t2, "/2000"));
        assertEquals(b.s12, versionAt(t2, "/1000/2000"));
        // the new version of chapter 2 has the rows of the old one (copied), so its sections are still there
        assertEquals(b.s21, versionAt(t2, "/2000/1000"));
    }

    @Test
    void resolvesUnderALabelAndFollowsMovesOfTheLabel() throws Exception {
        Book b = book();
        for (String g : List.of(b.ch1, b.ch2, b.s11, b.s12, b.s21, b.s22)) {
            label(g, "APPROVED");
        }
        // everything moves on after approval
        String s11b = newMinor(b.s11);
        newMinor(b.ch1);
        newMinor(b.s22);
        Node approved = resolve(b.book, "APPROVED", 10);
        assertEquals("Book(Ch1(S11,S12),Ch2(S21,S22))", shape(approved));
        assertEquals(b.s11, versionAt(approved, "/1000/1000"));
        assertEquals(b.ch1, versionAt(approved, "/1000"));
        assertEquals(b.s22, versionAt(approved, "/2000/2000"));
        // the label moves to the new version of S11
        label(s11b, "APPROVED");
        assertEquals(s11b, versionAt(resolve(b.book, "APPROVED", 10), "/1000/1000"));
        // and CURRENT is untouched by all this
        assertEquals(s11b, versionAt(resolve(b.book, null, 10), "/1000/1000"));
    }

    @Test
    void earlyBoundLateBoundAndLabelBoundRowsMix() throws Exception {
        String book = newRoot("Book");
        String a = newRoot("A");
        String bb = newRoot("B");
        String c = newRoot("C");
        String a2 = newMinor(a);
        String bb2 = newMinor(bb);
        String c2 = newMinor(c);
        label(bb, "GOLD");
        add(book, a, Position.last(), "version", a);      // early: the first version of A
        add(book, bb, Position.last(), "label", "GOLD");   // label: the version of B that carries GOLD
        add(book, c);                                      // late: CURRENT of C
        Node t = resolve(book, null, 5);
        assertEquals(a, versionAt(t, "/1000"));
        assertEquals(bb, versionAt(t, "/2000"));
        assertEquals(c2, versionAt(t, "/3000"));
        // GOLD moves, a newer version of A appears, C moves on
        label(bb2, "GOLD");
        newMinor(a2);
        String c3 = newMinor(c2);
        Node t2 = resolve(book, null, 5);
        assertEquals(a, versionAt(t2, "/1000"));
        assertEquals(bb2, versionAt(t2, "/2000"));
        assertEquals(c3, versionAt(t2, "/3000"));
    }

    @Test
    void precedenceIsBoundVersionThenBindingLabelThenAssemblyLabelThenCurrent() throws Exception {
        String book = newRoot("Book");
        String a = newRoot("A");
        String b = newRoot("B");
        String c = newRoot("C");
        String d = newRoot("D");
        String a2 = newMinor(a);
        String b2 = newMinor(b);
        String c2 = newMinor(c);
        String d2 = newMinor(d);
        label(a2, "REL");   // the assembly label sits on the second version of all four
        label(b2, "REL");
        label(c2, "REL");
        label(d2, "REL");
        label(b, "PIN");
        add(book, a, Position.last(), "version", a);    // bound: beats the assembly label
        add(book, b, Position.last(), "label", "PIN");  // binding label beats the assembly label
        add(book, c);                                   // late: takes the assembly label
        Node withLabel = resolve(book, "REL", 5);
        assertEquals(a, versionAt(withLabel, "/1000"));
        assertEquals(b, versionAt(withLabel, "/2000"));
        assertEquals(c2, versionAt(withLabel, "/3000"));
        // without an assembly label the late row takes CURRENT (here the same version, so move CURRENT away)
        newMinor(c2);
        Node without = resolve(book, null, 5);
        assertNotEquals(c2, versionAt(without, "/3000"));
        assertEquals(c2, versionAt(resolve(book, "REL", 5), "/3000"));
    }

    @Test
    void useNodeLabelPassesTheNodesLabelToItsSubtree() throws Exception {
        Book b = book();
        String ch1b = newMinor(b.ch1);
        String s11b = newMinor(b.s11);
        label(b.ch1, "REL");
        label(b.s11, "REL");
        label(b.s12, "REL");
        // Ch1 is bound by label REL; its own rows (S11, S12 late) follow REL only when the row says so
        DMSSession s = system();
        Containment row = ContainmentService.rows(s, (VersionableObject) s.getObjectFromGuid(b.book)).get(0);
        ContainmentService.rebind(s, row, Binding.label("REL"));
        s.commit();
        Node plain = resolve(b.book, null, 5);
        assertEquals(b.ch1, versionAt(plain, "/1000"));
        assertEquals(s11b, versionAt(plain, "/1000/1000"), "the subtree is late bound: CURRENT");
        DMSSession s2 = system();
        Containment row2 = ContainmentService.rows(s2, (VersionableObject) s2.getObjectFromGuid(b.book)).get(0);
        ContainmentService.rebind(s2, row2, Binding.label("REL").useNodeLabel(true));
        s2.commit();
        Node passed = resolve(b.book, null, 5);
        assertEquals(b.ch1, versionAt(passed, "/1000"));
        assertEquals(b.s11, versionAt(passed, "/1000/1000"), "REL was passed down");
        assertEquals(b.s12, versionAt(passed, "/1000/2000"));
        assertNotEquals(ch1b, versionAt(passed, "/1000"));
    }

    @Test
    void anUnresolvableLabelMarksTheNodeAndTheSiblingsStillResolve() throws Exception {
        Book b = book();
        label(b.s12, "REL");
        label(b.ch1, "REL");
        Node t = resolve(b.book, "REL", 5);
        Node ch1 = nodeAt(t, "/1000");
        assertEquals(Node.State.RESOLVED, ch1.state());
        assertEquals(Node.State.RESOLVED, nodeAt(t, "/1000/2000").state());
        Node s11 = nodeAt(t, "/1000/1000");
        assertEquals(Node.State.UNRESOLVED, s11.state());
        assertTrue(s11.reason().contains("REL"), s11.reason());
        // Ch2 has no REL either: unresolved, its sections are not walked
        Node ch2 = nodeAt(t, "/2000");
        assertEquals(Node.State.UNRESOLVED, ch2.state());
        assertTrue(ch2.children().isEmpty());
        assertEquals(b.s12, versionAt(t, "/1000/2000"));
    }

    @Test
    void maxDepthTruncatesAndIsCapped() throws Exception {
        Book b = book();
        Node t = resolve(b.book, null, 1);
        assertEquals("Book(Ch1,Ch2)", shape(t));
        assertTrue(nodeAt(t, "/1000").truncated());
        assertFalse(nodeAt(resolve(b.book, null, 2), "/1000/1000").truncated());
        // a chain of 25 documents: 100 is capped at 20 levels below the root
        String top = newRoot("N0");
        String prev = top;
        for (int i = 1; i <= 25; i++) {
            String n = newRoot("N" + i);
            add(prev, n);
            prev = n;
        }
        Node deep = resolve(top, null, 100);
        assertEquals(21, deep.flatten().size());
        assertTrue(deep.flatten().get(20).truncated());
    }

    @Test
    void childrenComeInOrderNumberOrder() throws Exception {
        String book = newRoot("Book");
        String a = newRoot("A");
        String b = newRoot("B");
        String c = newRoot("C");
        add(book, a);
        add(book, b);
        add(book, c, Position.first());
        assertEquals("Book(C,A,B)", shape(resolve(book, null, 3)));
    }

    @Test
    void aLargeTreeIsResolvedWithAFewQueriesPerLevel() throws Exception {
        String root = newRoot("Root");
        // 10 chapters of 19 sections: 200 nodes below the root
        DMSSession s = system();
        for (int i = 0; i < 10; i++) {
            String ch = newRoot("Ch" + i);
            addIn(s, root, ch, Position.last(), "late", null);
            for (int j = 0; j < 19; j++) {
                String sec = newRoot("S" + i + "-" + j);
                addIn(s, ch, sec, Position.last(), "late", null);
            }
        }
        s.commit();
        Statistics st = sessionFactory.getStatistics();
        st.setStatisticsEnabled(true);
        st.clear();
        Node t = resolve(root, null, 5);
        long queries = st.getPrepareStatementCount();
        assertEquals(201, t.flatten().size());
        assertTrue(queries < 40, "queries: " + queries);
    }
}
