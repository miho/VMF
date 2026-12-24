"""Incoming references I1-I3 on generated models, alongside typescript/references.ts."""

import gc
import weakref
from dataclasses import replace
from typing import Callable

import vmf_runtime as vmf
from eu.mihosoft.vmf.portable.collections.model import Item as Choice, Member, ModelSnapshot as Sets, Picks, Team
from eu.mihosoft.vmf.portable.equality.model import (
    ListChild, ListChildProperties, ListModel, ModelProperties, ModelSnapshot as Graph,
    ReadOnlyListChildProperties, Reference,
)
from eu.mihosoft.vmf.portable.equalitymodes.model import DefaultEq, ModelSnapshot as Equality, Target
from eu.mihosoft.vmf.portable.immutable.model import ImmutableType, ModelSnapshot as Values, Tint
from eu.mihosoft.vmf.portable.references.model import Holder, Item, ModelSnapshot as Links, Partner

if not __debug__:
    raise RuntimeError("Enable Python assertions for conformance checks")


def same(actual: tuple[vmf.ReferenceUsage, ...], expected: tuple[vmf.ReferenceUsage, ...]) -> None:
    assert len(actual) == len(expected)
    for a, b in zip(actual, expected):
        assert a.owner is b.owner and a.property is b.property and a.position == b.position


def with_getter(
    registry: vmf.SnapshotRegistry, model: type, name: str, getter: Callable[[object], object]
) -> vmf.SnapshotRegistry:
    return vmf.SnapshotRegistry([
        replace(schema, properties=tuple(
            replace(prop, get=getter) if prop.name == name else prop for prop in schema.properties
        )) if schema.runtime_type is model else schema
        for schema in registry.types
    ])


def occurrences() -> None:
    holder, target, twin = Holder(), Item(), Item()
    holder.item = target
    holder.items.add(target)
    holder.items.add(twin)
    holder.items.add(target)
    with Links.index_references(holder) as index:
        before = index.find_usages(target.as_read_only())
        assert isinstance(before, tuple)
        assert [(u.property.name, u.position) for u in before] == [("item", None), ("items", 0), ("items", 2)]
        assert len(index.find_usages(twin)) == 1
        holder.items.remove_at(0)
        same(index.find_usages(target), Links.find_usages(holder, target))
        assert before[2].position == 2 and index.find_usages(target)[1].position == 1
    index.close()
    try:
        index.find_usages(target)
    except RuntimeError:
        pass
    else:
        raise AssertionError("Closed index accepted a lookup")

    # Native reference lists reject None. Registry getters can still expose sparse slots.
    sparse = with_getter(Links.registry, Holder, "items", lambda owner: [target, None, twin, target])
    assert vmf.find_usages(holder, target, sparse)[2].position == 3

    pair, other = Partner(), Partner()
    with Links.index_references(other) as inverse:
        pair.partner = other
        assert inverse.find_usages(pair)[0].owner is other and not inverse.find_usages(other)
        pair.partner = None
        assert not inverse.find_usages(pair)

    base = ImmutableType(name="value")
    tint = Tint(base=base)
    with Values.index_references(tint) as immutable:
        assert immutable.find_usages(base)[0].owner is tint

    # A content-equal target with the same hash is still a different identity.
    first, second = Target(), Target()
    assert first == second and first is not second
    root = DefaultEq(reference=first)
    with Equality.index_references(root) as by_identity:
        assert not Equality.find_usages(root, second) and not by_identity.find_usages(second)
        first.name = "Changed hash"
        assert by_identity.find_usages(first)[0].owner is root


def sets() -> None:
    picks, first, target = Picks(), Choice(), Choice()
    with Sets.index_references(picks) as index:
        picks.choices.add(first)
        picks.choices.add(target)
        picks.favorites.add(target)
        assert [u.position for u in index.find_usages(target)] == [1, None]
        picks.choices.remove_at(0)
        assert index.find_usages(target)[0].position == 0
        picks.favorites.remove(target)
        same(index.find_usages(target), Sets.find_usages(picks, target))
    team, member = Team(), Member()
    with Sets.index_references(member) as teams:
        team.members.add(member)
        assert teams.find_usages(team)[0].position == 0
        team.members.remove(member)
        assert not teams.find_usages(team)


def graph() -> None:
    root, outside, a, b = ListModel(), ListModel(), ListChild(), ListChild()
    target, other = Reference(), Reference()
    root.children.add(a)
    root.children.add(b)
    a.reference = b.reference = target
    a.sibling = b
    b.sibling = a
    view = root.as_read_only()
    with Graph.index_references(root) as index, Graph.index_references(view) as projected:
        def compare() -> None:
            for value in (target, other, a, b, root):
                same(index.find_usages(value), Graph.find_usages(root, value))
                same(projected.find_usages(value), Graph.find_usages(view, value))

        compare()
        assert not index.find_usages(root) and len(index.find_usages(a)) == 1
        use = projected.find_usages(target)[0]
        assert use.owner is a.as_read_only() and ListChildProperties.reference.matches(use)
        assert ReadOnlyListChildProperties.reference.matches(use) and not ModelProperties.reference.matches(use)
        root.children.move(0, 1)
        assert index.find_usages(target)[0].owner is b
        a.parent = outside
        compare()
        assert len(index.find_usages(target)) == 1 and len(index.find_usages(a)) == 1
        a.reference = other
        a.parent = root
        compare()
        root.vmf_changes.start()
        a.reference = target
        a.parent = outside
        root.vmf_changes.stop()
        change, move = root.vmf_changes.history
        compare()
        move.undo()
        compare()
        change.undo()
        compare()
        change.redo()
        compare()
        move.redo()
        compare()
        a.parent = root
        compare()
        completed = []

        def observe(batch: vmf.EditBatch) -> None:
            compare()
            assert batch.failed
            completed.append(batch)

        stop = root.vmf_changes.after_edit(observe)
        failure = RuntimeError("partial")
        try:
            with root.vmf_changes.edit():
                a.reference = other
                with root.vmf_changes.edit():
                    b.parent = None
                raise failure
        except RuntimeError as error:
            assert error is failure
        assert len(completed) == 1
        stop()
        # A live index reads tentative changes without caching them. Register it before the edit.
        with Graph.index_references(root) as pending:
            try:
                with root.vmf_changes.atomic_edit():
                    a.reference = target
                    same(pending.find_usages(target), Graph.find_usages(root, target))
                    compare()
                    try:
                        Graph.index_references(root)
                    except RuntimeError as error:
                        assert "atomic edit" in str(error)
                    else:
                        raise AssertionError("opening a subscription during an atomic edit must fail")
                    raise failure
            except RuntimeError as error:
                assert error is failure
            compare()
            same(pending.find_usages(target), Graph.find_usages(root, target))
            same(pending.find_usages(other), Graph.find_usages(root, other))

        def nested(event: vmf.ModelChange) -> None:
            if event.new_value is target:
                a.reference = other

        off = a.vmf_changes.add_listener(nested)
        a.reference = target
        off()
        compare()


def incremental() -> None:
    reads = 0

    def counted(owner: object) -> object:
        nonlocal reads
        reads += 1
        assert isinstance(owner, ListChild)
        return owner.reference

    registry = with_getter(Graph.registry, ListChild, "reference", counted)
    root, target = ListModel(), Reference()
    for _ in range(128):
        root.children.add(ListChild())
    with vmf.ReferenceIndex(root, registry) as index:
        first = root.children.at(0)
        first.name = "Unrelated"
        index.find_usages(target)
        assert reads == 128
        first.reference = Reference()
        first.reference = target
        assert index.find_usages(target)[0].owner is first and reads == 129


def lifecycle() -> None:
    root = ListModel()
    child = ListChild(reference=Reference())
    root.children.add(child)
    index = Graph.index_references(root)
    released = weakref.ref(index)
    index.close()
    del index
    gc.collect()
    assert released() is None, "A subscription retained the closed index"
    with Graph.index_references(root) as active:
        previous = weakref.ref(child.reference)
        child.reference = Reference()
        gc.collect()
        assert previous() is None, "A removed target was retained until the next lookup"
        assert active.find_usages(child.reference)[0].owner is child
        removed = weakref.ref(child)
        root.children.remove_at(0)
        del child
        gc.collect()
        assert removed() is None, "A detached owner was retained until the next lookup"
    child = ListChild(reference=Reference())
    root.children.add(child)
    view = root.as_read_only()
    assert view.children is view.children
    projected = Graph.index_references(view)
    refs = [weakref.ref(x) for x in (root, child, child.reference, view)]
    projected.close()
    del root, child, view
    gc.collect()
    assert all(ref() is None for ref in refs), "Closed index or projection cache retained a model"


occurrences()
sets()
graph()
incremental()
lifecycle()
