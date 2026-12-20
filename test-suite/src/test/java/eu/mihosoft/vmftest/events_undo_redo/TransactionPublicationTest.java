/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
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
 * M. Hoffer, C. Poliwoda, & W. Wuttke. (2013). Visual reflection library:
 * a framework for declarative GUI programming. InComputing and Visualization in Science, 2013, 16(4),
 * 181–192. http://dx.doi.org/10.1007/s00791-014-0230-y
 */
package eu.mihosoft.vmftest.events_undo_redo;

import eu.mihosoft.vcollections.VList;
import eu.mihosoft.vmf.runtime.core.Change;
import eu.mihosoft.vmf.runtime.core.Changes;
import eu.mihosoft.vmf.runtime.core.Transaction;
import eu.mihosoft.vmf.runtime.core.VObject;
import eu.mihosoft.vmftest.collectioncontract.Catalog;
import eu.mihosoft.vmftest.referenceends.Station;
import eu.mihosoft.vmftest.referenceends.Workshop;
import eu.mihosoft.vmf.runtime.core.UndoHistory;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class TransactionPublicationTest {
    @Test
    public void liveHistoryRejectsReentryAndReportsInterruptedReplay() {
        var child = ChildListContainment.newInstance();
        var changes = child.vmf().changes();
        var history = UndoHistory.open(child);
        var failure = new IllegalArgumentException("observer");
        var listener = changes.addLocalListener(event -> {
            assertThrows(IllegalStateException.class, history::undo);
            if (event.isReplay()) throw failure;
        });
        child.setName("A");
        assertTrue(history.canUndo());
        var interrupted = assertThrows(IllegalStateException.class, history::undo);
        assertSame(failure, interrupted.getCause());
        assertFalse(history.canUndo());
        assertFalse(history.canRedo());
        listener.unsubscribe();
        history.close();
    }

    @Test
    public void replayIsVisibleToLocalAndRecursiveObserversButNotInheritedByTheirEdits() {
        var parent = ParentListContainment.newInstance();
        var child = ChildListContainment.newInstance();
        parent.getChildren().add(child);
        var changes = parent.vmf().changes();
        var local = new ArrayList<Change>();
        var recursive = new ArrayList<Change>();
        child.vmf().changes().addLocalListener(event -> {
            local.add(event);
            if (event.isReplay() && child.getName() == null) child.setName("listener");
        });
        changes.addRecursiveListener(recursive::add);
        changes.start();
        child.setName("recorded");
        changes.stop();
        var tx = changes.transactions().get(0);
        var entry = tx.changes().get(0);
        tx.undo();
        assertEquals("listener", child.getName());
        entry.apply(child);
        assertEquals("recorded", child.getName());

        // The listener's edit reaches the parent before the original notification.
        assertEquals(List.of(false, true, false, true), replayFlags(local));
        assertEquals(List.of(false, false, true, true), replayFlags(recursive));
        assertFalse(entry.isReplay());

        var other = ChildListContainment.newInstance();
        var copies = new ArrayList<Change>();
        other.vmf().changes().addLocalListener(copies::add);
        entry.apply(other);
        assertEquals("recorded", other.getName());
        assertFalse(copies.get(0).isReplay());
        copies.get(0).undo(); // an unrecorded live event
        assertFalse(copies.get(1).isReplay());
    }

    @Test
    public void nativeCollectionEditsMarkBothUndoAndRedo() {
        var catalog = Catalog.newInstance();
        var workshop = Workshop.newInstance();
        var station = Station.newInstance();
        assertReplay(catalog, () -> catalog.getTags().add("tag"));
        assertReplay(catalog, () -> catalog.getLabels().put(1, "label"));
        assertReplay(workshop, () -> workshop.getStations().add(station));
        assertReplay(workshop, () -> workshop.getFavorites().add(station));
        var parent = HistoryNode.newInstance();
        assertReplay(parent, () -> parent.getChildren().add(HistoryNode.newInstance()));
    }

    private static void assertReplay(VObject owner, Runnable edit) {
        var changes = owner.vmf().changes();
        var events = new ArrayList<Change>();
        var projected = new ArrayList<Change>();
        var listener = changes.addLocalListener(events::add);
        var view = owner.asReadOnly().vmf().changes().addLocalListener(projected::add);
        changes.start();
        edit.run();
        changes.stop();
        var tx = changes.transactions().get(0);
        tx.undo();
        tx.changes().forEach(change -> change.apply(change.object()));
        listener.unsubscribe();
        view.unsubscribe();
        assertEquals(List.of(false, true, true), replayFlags(events));
        assertEquals(replayFlags(events), replayFlags(projected));
    }

    private static List<Boolean> replayFlags(List<Change> events) {
        return events.stream().map(Change::isReplay).collect(Collectors.toList());
    }

    @Test
    public void replayScopeEndsEvenIfAnObserverThrows() {
        var node = ChildListContainment.newInstance();
        var changes = node.vmf().changes();
        changes.start();
        node.setName("recorded");
        changes.stop();
        var failure = new IllegalStateException("during undo");
        var events = new ArrayList<Change>();
        changes.addLocalListener(event -> {
            events.add(event);
            if (event.isReplay()) throw failure;
        });
        assertSame(failure, assertThrows(IllegalStateException.class, changes.all().get(0)::undo));
        node.setName("fresh");
        assertTrue(events.get(0).isReplay());
        assertFalse(events.get(1).isReplay());
    }

    @Test
    public void historyViewsStayLiveAndRejectMembershipChanges() {
        var node = ChildListContainment.newInstance();
        var changes = node.vmf().changes();
        var all = changes.all();
        var transactions = changes.transactions();

        changes.start();
        try {
            node.setName("first");
            changes.publishTransaction();
            assertReadOnly(all);
            assertReadOnly(transactions);

            var first = all.get(0);
            var firstTransaction = transactions.get(0);
            assertSame(first, firstTransaction.changes().get(0));
            assertThrows(UnsupportedOperationException.class, firstTransaction.changes()::clear);
            assertThrows(UnsupportedOperationException.class, () -> firstTransaction.changes().remove(0));

            node.setName("second");
            changes.publishTransaction();
            assertEquals(2, all.size());
            assertEquals(List.of("first", "second"), names(changes));
            assertSame(all, changes.all());
            assertSame(transactions, changes.transactions());

            changes.clear();
            assertTrue(all.isEmpty());
            assertTrue(transactions.isEmpty());
            assertSame(first, firstTransaction.changes().get(0));
        } finally {
            changes.stop();
        }
    }

    @Test
    public void historyEventsExposeTheReadOnlyViewAndOriginalEntries() {
        var node = ChildListContainment.newInstance();
        var changes = node.vmf().changes();
        var all = changes.all();
        var transactions = changes.transactions();
        var addedChanges = new ArrayList<Change>();
        var removedChanges = new ArrayList<Change>();
        var addedTransactions = new ArrayList<Transaction>();
        var removedTransactions = new ArrayList<Transaction>();
        var changeObserver = all.addChangeListener(event -> {
            assertSame(all, event.source());
            if (event.wasAdded()) {
                assertThrows(UnsupportedOperationException.class, () -> event.source().remove(0));
                addedChanges.addAll(event.added().elements());
            }
            if (event.wasRemoved()) removedChanges.addAll(event.removed().elements());
        });
        var transactionObserver = transactions.addChangeListener(event -> {
            assertSame(transactions, event.source());
            if (event.wasAdded()) {
                assertThrows(UnsupportedOperationException.class, event.source()::clear);
                addedTransactions.addAll(event.added().elements());
            }
            if (event.wasRemoved()) removedTransactions.addAll(event.removed().elements());
        });
        try {
            changes.start();
            node.setName("recorded");
            changes.stop();
            assertEquals(1, addedChanges.size());
            assertEquals(1, addedTransactions.size());
            assertSame(all.get(0), addedChanges.get(0));
            assertSame(transactions.get(0), addedTransactions.get(0));

            changes.clear();
            assertEquals(addedChanges, removedChanges);
            assertEquals(addedTransactions, removedTransactions);
        } finally {
            transactionObserver.unsubscribe();
            changeObserver.unsubscribe();
            changes.stop();
        }
    }

    private static <T> void assertReadOnly(VList<T> view) {
        T first = view.get(0);
        assertThrows(UnsupportedOperationException.class, () -> view.add(first));
        assertThrows(UnsupportedOperationException.class, () -> view.addAll(new int[]{0}, List.of(first)));
        assertThrows(UnsupportedOperationException.class, () -> view.set(0, first));
        assertThrows(UnsupportedOperationException.class, () -> view.setAll(0, List.of(first)));
        assertThrows(UnsupportedOperationException.class, () -> view.remove(0));
        assertThrows(UnsupportedOperationException.class, () -> view.remove(first));
        assertThrows(UnsupportedOperationException.class, () -> view.removeAll(0));
        assertThrows(UnsupportedOperationException.class, () -> view.removeIf(element -> true));
        assertThrows(UnsupportedOperationException.class, () -> view.subList(0, 1).clear());
        assertThrows(UnsupportedOperationException.class, view::clear);

        var iterator = view.iterator();
        assertSame(first, iterator.next());
        assertThrows(UnsupportedOperationException.class, iterator::remove);
        assertSame(first, view.get(0));
    }

    @Test
    public void explicitPublicationFailureKeepsCommittedTransactionAndRecordsLaterEditsOnce() {
        var node = ChildListContainment.newInstance();
        var changes = node.vmf().changes();
        var expected = new IllegalStateException("observer failed");
        changes.start();
        try {
            var throwing = changes.transactions().addChangeListener(event -> {
                if (event.wasAdded()) throw expected;
            });
            try {
                node.setName("first");
                assertSame(expected, assertThrows(IllegalStateException.class, changes::publishTransaction));
                assertTrue(changes.isModelVersioningEnabled());
                assertEquals(List.of("first"), names(changes));
            } finally {
                throwing.unsubscribe();
            }

            changes.publishTransaction();
            assertEquals(List.of("first"), names(changes));
            node.setName("second");
            changes.publishTransaction();
            assertEquals(List.of("first", "second"), names(changes));
        } finally {
            changes.stop();
        }
    }

    @Test
    public void nestedPublicationDeliversOnlyNewRangesInSynchronousOrder() {
        var node = ChildListContainment.newInstance();
        var changes = node.vmf().changes();
        var order = new ArrayList<String>();
        changes.start();
        var first = changes.transactions().addChangeListener(event -> {
            var name = name(event.added().elements().get(0));
            order.add("first " + name);
            if (name.equals("outer") && order.size() == 1) {
                // Publishing an already committed range has no event.
                changes.publishTransaction();
                node.setName("nested");
                changes.publishTransaction();
                node.setName("next");
            }
        });
        var second = changes.transactions().addChangeListener(event ->
                order.add("second " + name(event.added().elements().get(0))));
        try {
            node.setName("outer");
            changes.publishTransaction();
            assertEquals(List.of("outer", "nested"), names(changes));
            assertEquals(List.of("first outer", "first nested", "second nested", "second outer"), order);
            changes.publishTransaction();
            assertEquals(List.of("outer", "nested", "next"), names(changes));
            assertEquals(List.of("first outer", "first nested", "second nested", "second outer",
                    "first next", "second next"), order);
        } finally {
            first.unsubscribe();
            second.unsubscribe();
            changes.stop();
        }
    }

    @Test
    public void stoppingCleansUpAndAllowsRestartWhenPublicationObserverThrowsAnError() {
        var node = ChildListContainment.newInstance();
        var changes = node.vmf().changes();
        var expected = new AssertionError("observer failed");
        changes.start();
        var throwing = changes.transactions().addChangeListener(event -> {
            if (event.wasAdded()) throw expected;
        });
        try {
            node.setName("recorded");
            assertSame(expected, assertThrows(AssertionError.class, changes::stop));
        } finally {
            throwing.unsubscribe();
        }

        assertFalse(changes.isModelVersioningEnabled());
        assertThrows(RuntimeException.class, changes::startTransaction);
        node.setName("after stop");
        changes.stop();
        assertEquals(1, changes.all().size());
        assertEquals(List.of("recorded"), names(changes));

        changes.start();
        node.setName("restart");
        changes.stop();
        assertEquals(List.of("restart"), names(changes));
    }

    private static List<String> names(Changes changes) {
        return changes.transactions().stream().map(TransactionPublicationTest::name).collect(Collectors.toList());
    }

    private static String name(Transaction transaction) {
        assertEquals(1, transaction.changes().size());
        return (String) transaction.changes().get(0).propertyChange().orElseThrow().newValue();
    }
}
