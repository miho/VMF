/*
 * Copyright 2017-2024 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
 * Copyright 2017-2019 Goethe Center for Scientific Computing, University Frankfurt. All rights reserved.
 * Copyright 2017 Samuel Michaelis. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * If you use this software for scientific research then please cite the following publication(s):
 *
 * M. Hoffer, C. Poliwoda, & G. Wittum. (2013). Visual reflection library:
 * a framework for declarative GUI programming on the Java platform.
 * Computing and Visualization in Science, 2013, 16(4),
 * 181–192. http://doi.org/10.1007/s00791-014-0230-y
 */
package eu.mihosoft.vmftest.events_undo_redo;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import eu.mihosoft.vmf.runtime.core.Change;
import eu.mihosoft.vmf.runtime.core.Transaction;
import eu.mihosoft.vmf.runtime.core.VObject;
import eu.mihosoft.vmf.runtime.core.internal.VObjectInternal;
import eu.mihosoft.vmftest.diff.NodeToDiff;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import vjavax.observer.Subscription;

public class UndoRedoWithContainmentTest {
    private static Transaction record(VObject owner, Runnable edit) {
        var changes = owner.vmf().changes();
        changes.start();
        try {
            changes.startTransaction();
            edit.run();
            changes.publishTransaction();
        } finally {
            changes.stop();
        }
        assertEquals(1, changes.transactions().size());
        return changes.transactions().get(0);
    }

    @Test
    public void aReplacementUsesTheLiveSlotAndRechecksNewListeners() {
        var parent = HistoryNode.newInstance();
        var original = HistoryNode.newInstance();
        var replacement = HistoryNode.newInstance();
        var intervening = HistoryNode.newInstance();
        parent.getChildren().add(original);
        var tx = record(parent, () -> parent.getChildren().set(0, replacement));
        tx.undo();
        assertChildren(parent, original);
        assertNull(((VObjectInternal) replacement)._vmf_getContainer());

        parent.getChildren().set(0, intervening);
        assertFalse(tx.redo());
        assertChildren(parent, intervening);
        var links = new ArrayList<Change>();
        intervening.vmf().changes().addLocalListener(links::add);
        // Direct apply is unconditional. Detach the actual child, even if it is
        // equal to the one in the recording.
        tx.changes().get(0).apply(parent);
        assertChildren(parent, replacement);
        assertNull(((VObjectInternal) intervening)._vmf_getContainer());
        assertEquals(1, links.size());
        assertTrue(links.get(0).isReplay());

        var notifications = new AtomicInteger();
        parent.getChildren().addChangeListener(event -> {
            assertTrue(event.wasSet());
            assertSame(parent.getChildren(), event.source());
            assertSame(replacement, event.removed().elements().get(0));
            assertSame(original, event.added().elements().get(0));
            notifications.incrementAndGet();
        });
        tx.undo();
        assertChildren(parent, original);
        assertEquals(1, notifications.get());
    }

    @Test
    public void anAtomicAbortRestoresAReplayedReplacement() {
        var parent = HistoryNode.newInstance();
        var first = HistoryNode.newInstance();
        var second = HistoryNode.newInstance();
        parent.getChildren().add(first);
        var tx = record(parent, () -> parent.getChildren().set(0, second));
        var abort = new IllegalStateException("abort");
        assertSame(abort, org.junit.Assert.assertThrows(IllegalStateException.class, () ->
                parent.vmf().atomicEdit(() -> {
                    tx.undo();
                    assertChildren(parent, first);
                    throw abort;
                })));
        assertChildren(parent, second);
        assertNull(((VObjectInternal) first)._vmf_getContainer());
        tx.undo();
        assertChildren(parent, first);
        assertTrue(tx.redo());
        assertChildren(parent, second);
    }

    @Test
    public void checkedSingleChangeDoesNotTakeAChildFromAnotherOwner() {
        var a = ParentSingleContainment.newInstance();
        var b = ParentSingleContainment.newInstance();
        var child = ChildSingleContainment.newInstance();
        var addition = record(a, () -> a.setChild(child)).changes().get(0);
        addition.undo();
        assertTrue(addition.isRedoable());
        assertTrue(addition.redo());
        assertSame(a, child.getParent());
        addition.undo();
        b.setChild(child);
        assertFalse(addition.isRedoable());
        assertFalse(addition.redo());
        assertNull(a.getChild());
        assertSame(b, child.getParent());

        var removal = record(b, () -> b.setChild(null)).changes().get(0);
        a.setChild(child);
        assertFalse(removal.isUndoable());
        removal.undo();
        assertNull(b.getChild());
        assertSame(child, a.getChild());
        assertSame(a, child.getParent());
    }

    @Test
    public void unnamedContainerRemovalRestoresTheSameChild() {
        var parent = NodeToDiff.newInstance();
        var child = NodeToDiff.newInstance();
        parent.getChildren().add(child);
        var tx = record(parent, () -> parent.getChildren().remove(0));
        assertTrue(tx.isUndoable());
        tx.undo();
        assertEquals(1, parent.getChildren().size());
        assertSame(child, parent.getChildren().get(0));
        assertSame(parent, ((VObjectInternal) child)._vmf_getContainer());
        tx.changes().forEach(change -> change.apply(change.object()));
        assertTrue(parent.getChildren().isEmpty());
        assertNull(((VObjectInternal) child)._vmf_getContainer());
    }

    @Test
    public void unnamedContainerNotifiesButOnlyTheOwningListReplays() {
        var parent = HistoryNode.newInstance();
        var first = HistoryNode.newInstance();
        var middle = HistoryNode.newInstance();
        var last = HistoryNode.newInstance();
        parent.getChildren().addAll(List.of(first, middle, last));
        assertEquals(first, middle);
        assertEquals(middle, last);
        var ownership = new ArrayList<Change>();
        middle.vmf().changes().addLocalListener(ownership::add);

        for (int cycle = 0; cycle < 2; cycle++) {
            var tx = record(parent, () -> parent.getChildren().remove(1));
            assertEquals(1, tx.changes().size());
            assertEquals("children", tx.changes().get(0).propertyName());
            for (int undo = 0; undo < 2; undo++) {
                if (undo > 0) tx.changes().forEach(change -> change.apply(change.object()));
                assertChildren(parent, first, last);
                assertNull(((VObjectInternal) middle)._vmf_getContainer());
                assertTrue(tx.isUndoable());
                tx.undo();
                assertChildren(parent, first, middle, last);
                assertEquals(2, ownership.size());
                assertFalse(ownership.get(0).isUndoable());
                assertFalse(ownership.get(1).isUndoable());
                var detach = ownership.get(0).propertyChange().orElseThrow();
                var attach = ownership.get(1).propertyChange().orElseThrow();
                assertSame(parent, detach.oldValue());
                assertNull(detach.newValue());
                assertNull(attach.oldValue());
                assertSame(parent, attach.newValue());
                ownership.clear();
            }
        }
    }

    private static void assertChildren(HistoryNode owner, HistoryNode... children) {
        assertEquals(children.length, owner.getChildren().size());
        for (int i = 0; i < children.length; i++) {
            assertSame(children[i], owner.getChildren().get(i));
            assertSame(owner, ((VObjectInternal) children[i])._vmf_getContainer());
        }
    }

    @Test
    public void staleUnnamedRemovalDoesNotOverwriteInterveningEdit() {
        var parent = HistoryNode.newInstance();
        var child = HistoryNode.newInstance();
        var other = HistoryNode.newInstance();
        parent.getChildren().add(child);
        var tx = record(parent, () -> parent.getChildren().remove(0));
        parent.getChildren().add(other);
        assertFalse(tx.isUndoable());
        tx.undo();
        assertChildren(parent, other);
        assertNull(((VObjectInternal) child)._vmf_getContainer());
    }

    @Test
    public void declaredOppositeStillFollowsOwningListDuringReplay() {
        var parent = ParentListContainment.newInstance();
        var child = ChildListContainment.newInstance();
        parent.getChildren().add(child);
        var tx = record(parent, () -> parent.getChildren().remove(0));
        assertEquals(1, tx.changes().size());
        assertTrue(tx.isUndoable());
        tx.undo();
        assertSame(parent, child.getParent());
        assertSame(child, parent.getChildren().get(0));
        tx.changes().forEach(change -> change.apply(change.object()));
        assertNull(child.getParent());
        assertTrue(parent.getChildren().isEmpty());
    }

    @Test
    public void listenerChangesAffectNestedEventsButPreserveOuterDispatchOrder() {
        for (boolean recursive : new boolean[]{false, true}) {
            var node = ChildListContainment.newInstance();
            var changes = node.vmf().changes();
            List<String> delivery = new ArrayList<>();
            Subscription[] second = new Subscription[1];
            Subscription[] replacement = new Subscription[1];

            var first = changes.addListener(change -> {
                String value = (String) change.propertyChange().orElseThrow().newValue();
                delivery.add("first " + value);
                if ("outer".equals(value)) {
                    second[0].unsubscribe();
                    replacement[0] = changes.addListener(nested -> delivery.add(
                            "replacement " + nested.propertyChange().orElseThrow().newValue()), recursive);
                    node.setName("nested");
                }
            }, recursive);
            second[0] = changes.addListener(
                    change -> delivery.add("second " + change.propertyChange().orElseThrow().newValue()), recursive);

            node.setName("outer");
            assertThat(delivery, equalTo(List.of("first outer", "first nested", "replacement nested", "second outer")));

            first.unsubscribe();
            replacement[0].unsubscribe();
            delivery.clear();

            Subscription[] single = new Subscription[1];
            single[0] = changes.addListener(change -> {
                delivery.add("single " + change.propertyChange().orElseThrow().newValue());
                single[0].unsubscribe();
                changes.addListener(nested -> delivery.add(
                        "replacement " + nested.propertyChange().orElseThrow().newValue()), recursive);
                node.setName("nested again");
            }, recursive);
            node.setName("single outer");
            assertThat(delivery, equalTo(List.of("single single outer", "replacement nested again")));
        }
    }

    @Test
    public void unoRedoWithListContainmentTestViaListAdd() {

        ParentListContainment parent = ParentListContainment.newInstance();

        // count total change events
        AtomicInteger numChanges= new AtomicInteger(0);
        parent.vmf().changes().addListener(change -> {
            System.out.println("change: prop="+change.propertyName());
            numChanges.getAndIncrement();
        });

        // start the change recording
        parent.vmf().changes().start();

        // create child
        ChildListContainment child = ChildListContainment.newInstance();

        // count changes received by 'parent' properties
        AtomicInteger numChangesProp = new AtomicInteger(0);
        child.vmf().reflect().propertyByName("parent").ifPresent(p -> {
            p.addChangeListener(change -> numChangesProp.getAndIncrement());
        });

        // add the child to the containment collection which sets the parent
        parent.getChildren().add(child);

        assertThat("there's exactly one property 'parent' change", numChanges.get(), equalTo(1));
        assertThat("there's exactly one undoable change", parent.vmf().changes().all().size(), equalTo(1));
        assertThat("there is one change in total (second is fired only locally in child)", numChanges.get(), equalTo(1));

        // set a child property and see if changes are recorded in parent
        child.setName("my new name");

        assertThat("there are exactly two undoable change in the list", parent.vmf().changes().all().size(), equalTo(2));
    }

    @Test
    public void unoRedoWithListContainmentTestViaSetParent() {

        ParentListContainment parent = ParentListContainment.newInstance();

        // count total change events
        AtomicInteger numChanges= new AtomicInteger(0);
        parent.vmf().changes().addListener(change -> {
            System.out.println("change: prop="+change.propertyName());
            numChanges.getAndIncrement();
        });

        // start the change recording
        parent.vmf().changes().start();

        // create child
        ChildListContainment child = ChildListContainment.newInstance();

        // count changes received by 'parent' properties
        AtomicInteger numChangesProp = new AtomicInteger(0);
        child.vmf().reflect().propertyByName("parent").ifPresent(p -> {
            p.addChangeListener(change -> numChangesProp.getAndIncrement());
        });

        // set the parent which adds the child to the containment collection
        child.setParent(parent);

        assertThat("there's exactly one property 'parent' change", numChangesProp.get(), equalTo(1));
        assertThat("there's exactly one undoable change", parent.vmf().changes().all().size(), equalTo(1));
        assertThat("there is one changes in total (second is only fired locally in child)", numChanges.get(), equalTo(1));

        // set a child property and see if changes are recorded in parent
        child.setName("my new name");

        assertThat("there are exactly two undoable changes in the list", parent.vmf().changes().all().size(), equalTo(2));
    }

    @Test
    public void unoRedoWithSingleContainmentTest1() {

        ParentSingleContainment parent = ParentSingleContainment.newInstance();

        // count total change events
        AtomicInteger numChanges= new AtomicInteger(0);
        parent.vmf().changes().addListener(change -> {
            System.out.println("change: prop="+change.propertyName());
            numChanges.getAndIncrement();
        });

        // start the change recording
        parent.vmf().changes().start();

        // create child
        ChildSingleContainment child = ChildSingleContainment.newInstance();

        // count changes received by 'parent' properties
        AtomicInteger numChangesProp = new AtomicInteger(0);
        child.vmf().reflect().propertyByName("parent").ifPresent(p -> {
            p.addChangeListener(change -> numChangesProp.getAndIncrement());
        });

        // set child which sets the opposite as well
        parent.setChild(child);

        assertThat("there's exactly one property 'parent' change", numChangesProp.get(), equalTo(1));
        assertThat("there's exactly one undoable change", parent.vmf().changes().all().size(), equalTo(1));
        assertThat("there is one change in total (second is only fired locally in child)", numChanges.get(), equalTo(1));

        // set a child property and see if changes are recorded in parent
        child.setName("my new name");

        assertThat("there are exactly two undoable changes in the list", parent.vmf().changes().all().size(), equalTo(2));
    }

    @Test
    public void unoRedoWithSingleContainmentTest2() {

        ParentSingleContainment parent = ParentSingleContainment.newInstance();

        // count total change events
        AtomicInteger numChanges= new AtomicInteger(0);
        parent.vmf().changes().addListener(change -> {
            System.out.println("change: prop="+change.propertyName());
            numChanges.getAndIncrement();
        });

        // start the change recording
        parent.vmf().changes().start();

        // create child
        ChildSingleContainment child = ChildSingleContainment.newInstance();

        // count changes received by 'parent' properties
        AtomicInteger numChangesProp = new AtomicInteger(0);
        child.vmf().reflect().propertyByName("parent").ifPresent(p -> {
            p.addChangeListener(change -> numChangesProp.getAndIncrement());
        });

        // set the parent which sets the opposite as well
        child.setParent(parent);

        assertThat("there's exactly one property 'parent' change", numChangesProp.get(), equalTo(1));
        assertThat("there's exactly one undoable change", parent.vmf().changes().all().size(), equalTo(1));
        assertThat("there is one change in total (second is fired only locally in child)", numChanges.get(), equalTo(1));

        // set a child property and see if changes are recorded in parent
        child.setName("my new name");

        assertThat("there are exactly two undoable changes in the list", parent.vmf().changes().all().size(), equalTo(2));
    }
    @Test
    public void unoRedoWithSingleContainmentTestwithadditionalListener() {
        ParentSingleContainment parent = ParentSingleContainment.newInstance();

        // register non-recursive listener to reproduce issue #30
        // see https://github.com/miho/VMF/issues/30
        parent.vmf().changes().addListener(change -> {
            System.out.println("change: prop="+change.propertyName());
        }, false);

        // start the change recording
        parent.vmf().changes().start();

        // create child
        ChildSingleContainment child = ChildSingleContainment.newInstance();

        // set the parent which sets the opposite as well
        child.setParent(parent);

        assertThat("there's exactly one undoable change", parent.vmf().changes().all().size(), equalTo(1));

        // set a child property and see if changes are recorded in parent
        child.setName("my new name");

        assertThat("there are exactly two undoable changes in the list", parent.vmf().changes().all().size(), equalTo(2));
    }





}
