"""Exercise edit completion and rollback U1-U11 against generated models, alongside typescript/edits.ts."""

import gc
import weakref

import vmf_runtime as vmf
from eu.mihosoft.vmf.portable.delegation import model as q
from hosts.delegation import bindings, replacements
from eu.mihosoft.vmf.portable.equality.model import ListChild, ListChildProperties, ListModel, Reference
from eu.mihosoft.vmf.portable.collections.model import (
    Bin, Binding, Catalog, Inventory, Item, Member, Part, Product, Rate, Roster, Stock, Team,
)
from eu.mihosoft.vmf.portable.references.model import Directory, EntityOneB, EntityOneC, EntityTwoB, EntityTwoC, Partner
from eu.mihosoft.vmf.portable.tree.model import Box, Node
from eu.mihosoft.vmf.portable.documents.model import Catalog as Document, Section
from eu.mihosoft.vmf.portable.validation.model import Row, Sheet, Workbook

if not __debug__:
    raise RuntimeError("Enable Python assertions for conformance checks")


def values(batch: vmf.EditBatch) -> list[str]:
    return [change.new_value for change in batch.changes]


def edit_api() -> None:
    assert not hasattr(vmf, "edit") and not hasattr(vmf, "atomic_edit")
    root = Node()
    changes = root.vmf_changes
    entered = False

    async def async_action() -> None:
        nonlocal entered
        entered = True

    def deferred():
        root.name = "Applied"
        return async_action()

    with vmf.UndoHistory.open(root) as history:
        for run in (changes.edit, changes.atomic_edit):
            try:
                run(async_action)
            except TypeError as error:
                assert "synchronous" in str(error)
            else:
                raise AssertionError("accepted an async edit")
            assert not entered and not changes.is_editing and not history.can_undo
        for run, applied in ((changes.atomic_edit, False), (changes.edit, True)):
            try:
                run(deferred)
            except TypeError as error:
                assert "synchronous" in str(error)
            else:
                raise AssertionError("accepted a returned coroutine")
            assert not entered and history.can_undo == applied and (root.name == "Applied") == applied


def move() -> None:
    left, right, child, external = ListModel(), ListModel(), ListChild(), Reference()
    child.parent = left
    child.reference = external
    roots = (left, right, child)
    live: list[list[vmf.ModelChange]] = [[], [], []]
    batches: list[list[vmf.EditBatch]] = [[], [], []]

    def settled(i: int, batch: vmf.EditBatch) -> None:
        assert not roots[i].vmf_changes.is_editing and child.parent is right and child.name == "Final"
        batches[i].append(batch)

    for i, root in enumerate(roots):
        root.vmf_changes.add_listener(live[i].append)
        root.vmf_changes.after_edit(lambda batch, position=i: settled(position, batch))

    with left.vmf_changes.edit(), right.vmf_changes.edit():
        with child.vmf_changes.edit():
            child.parent = right
            child.name = "Final"
            external.name = "Outside"
        assert len(batches[2]) == 1 and not batches[0] and not batches[1]

    for i in range(len(roots)):
        events = batches[i][0].changes
        assert len(batches[i]) == 1 and isinstance(events, tuple) and len(events) == len(live[i])
        assert all(e.source is not external and e is original for e, original in zip(events, live[i]))
    removal = batches[0][0].changes[0]
    assert removal.kind == "remove" and isinstance(removal.values, tuple) and removal.values[0] is child
    assert any(e.kind == "add" and e.values and e.values[0] is child for e in batches[1][0].changes)
    assert any(e.property == "parent" and e.new_value is right for e in batches[2][0].changes)


def causal(record: bool) -> None:
    root, child = ListModel(), ListChild()
    changes = root.vmf_changes
    child.parent = root
    child.name = "A"
    live: list[str] = []
    batches: list[vmf.EditBatch] = []
    stop = changes.after_edit(batches.append)
    changes.add_listener(lambda event: live.append(event.new_value))

    def restore(event: vmf.ModelChange) -> None:
        if event.new_value == "B":
            child.name = "A"

    def rename() -> int:
        child.name = "B"
        assert changes.is_editing and not batches
        return 42

    off = child.vmf_changes.add_listener(restore)
    if record:
        changes.start()
    with changes.edit():
        result = changes.edit(rename)
    off()
    assert result == 42 and live == ["A", "B"] and values(batches[0]) == ["B", "A"]
    selected = ListChildProperties.name.select(batches[0].changes[0])
    assert selected is not None and selected.source is child and selected.new_value == "B"
    assert changes.is_recording == record and len(changes.history) == (2 if record else 0)
    if record:
        changes.stop()
        first, second = changes.history
        with changes.edit():
            second.undo()
            first.undo()
        with changes.edit():
            first.redo()
            second.redo()
        assert len(batches) == 3 and all(values(b) == ["B", "A"] for b in batches)
    stop()
    with changes.edit():
        child.name = "Unobserved"
    assert len(batches) == (3 if record else 1)


def subscriptions() -> None:
    root = ListModel()
    changes = root.vmf_changes
    batches: list[vmf.EditBatch] = []

    def collect(batch: vmf.EditBatch) -> None:
        cancel()
        batches.append(batch)

    with changes.edit():
        changes.after_edit(collect)
        with changes.edit():
            root.name = "Too early"
    root.name = "Unscoped"
    with changes.edit():
        pass
    assert not batches
    off = changes.after_edit(batches.append)
    cancel = changes.after_edit(batches.append)
    with changes.edit():
        root.name = "First"
        off()
        off()
        changes.after_edit(batches.append)
    assert len(batches) == 2 and batches[0] is batches[1]
    with changes.edit():
        root.name = "Second"
    assert len(batches) == 4 and batches[2] is batches[3]


def atomic() -> None:
    root = ListModel()
    changes = root.vmf_changes
    batches: list[vmf.EditBatch] = []
    changes.start()
    changes.after_edit(batches.append)
    with changes.edit():
        with root.vmf_changes.atomic_edit():
            root.name = "A"
            root.name = "B"
        try:
            with changes.edit():
                root.name = "C"
                raise RuntimeError("handled")
        except RuntimeError:
            assert root.name == "C"
    changes.stop()
    assert len(batches) == 1 and not batches[0].failed and values(batches[0]) == ["A", "B", "C"]
    assert len(changes.history) == 2 and len(changes.history[0].changes) == 2


def failures() -> None:
    root = ListModel()
    changes = root.vmf_changes
    batches: list[vmf.EditBatch] = []
    live, completion = RuntimeError("live"), ValueError("completion")

    def fail_live(event: vmf.ModelChange) -> None:
        raise live

    def fail_completion(batch: vmf.EditBatch) -> None:
        raise completion

    off = changes.add_listener(fail_live)
    first = changes.after_edit(fail_completion)
    changes.after_edit(batches.append)
    try:
        with changes.edit():
            root.name = "Partial"
    except RuntimeError as error:
        assert error is live and vmf.ModelChanges.suppressed_errors(error) == (completion,)
    else:
        raise AssertionError("Missing live failure")
    assert root.name == "Partial" and batches[0].failed and batches[0].failure is live
    off()
    try:
        with changes.edit():
            root.name = "Success"
    except ValueError as error:
        assert error is completion
    else:
        raise AssertionError("Missing completion failure")
    assert not batches[1].failed and not changes.is_editing
    first()
    try:
        with changes.edit(), root.vmf_changes.atomic_edit():
            root.name = "Rolled back"
            raise RuntimeError("atomic")
    except RuntimeError as error:
        assert str(error) == "atomic"
    else:
        raise AssertionError("Missing rollback failure")
    assert root.name == "Success" and len(batches) == 2

    def reenter(batch: vmf.EditBatch) -> None:
        if root.name == "Outer":
            root.name = "Unscoped"
            with changes.edit():
                root.name = "Inner"
            assert values(batch) == ["Outer"]

    changes.after_edit(reenter)
    with changes.edit():
        root.name = "Outer"
    assert len(batches) == 4 and values(batches[3]) == ["Inner"]
    try:
        with changes.edit():
            root.name = "Applied"
            raise RuntimeError("partial")
    except RuntimeError as error:
        assert batches[4].failure is error and root.name == "Applied"
    else:
        raise AssertionError("Missing action failure")


def live_history() -> None:
    root, child, external = ListModel(), ListChild(), ListModel()
    changes = root.vmf_changes
    history = vmf.UndoHistory.open(root)
    batches: list[vmf.EditBatch] = []
    cursors: list[bool] = []
    inverse: list[bool] = []
    fresh: list[bool] = []

    def observe(event: vmf.ModelChange) -> None:
        if event.property == "parent":
            inverse.append(event.is_replay)
            if event.is_replay:
                external.name = "derived" + str(len(inverse))

    def complete(batch: vmf.EditBatch) -> None:
        batches.append(batch)
        cursors.append(history.can_undo)

    child.vmf_changes.add_listener(observe)
    external.vmf_changes.add_listener(lambda event: fresh.append(event.is_replay))
    changes.after_edit(complete)
    with changes.edit():
        child.parent = root
        child.name = "Inspect"
    assert history.undo() == "applied" and child.parent is None
    try:
        with root.vmf_changes.atomic_edit():
            root.name = "discard"
            raise RuntimeError("rollback")
    except RuntimeError:
        assert history.can_redo and not history.can_undo and not root.name
    assert history.redo() == "applied" and child.parent is root
    assert cursors == [True, False, True]
    assert not any(c.is_replay for c in batches[0].changes)
    assert all(c.is_replay for batch in batches[1:] for c in batch.changes)
    assert inverse == [False, True, True] and fresh == [False, False]
    try:
        with changes.edit():
            child.name = "Applied"
            raise RuntimeError("partial")
    except RuntimeError as error:
        assert batches[3].failure is error and history.undo() == "applied" and child.name == "Inspect"

    def fail(event: vmf.ModelChange) -> None:
        raise RuntimeError("observer")

    off = changes.add_listener(fail)
    try:
        history.redo()
    except RuntimeError as error:
        assert str(error) == "observer" and history.can_undo and not history.can_redo and child.name == "Applied"
    else:
        raise AssertionError("Missing listener failure")
    off()
    history.close()


def release_steps() -> None:
    root = ListModel()
    history = vmf.UndoHistory.open(root, 1)
    child = ListChild()
    child.parent = root
    child.parent = None
    ref = weakref.ref(child)
    del child
    gc.collect()
    assert ref() is not None
    root.name = "evict"
    gc.collect()
    assert ref() is None

    history.clear()
    child = ListChild()
    child.parent = root
    assert history.undo() == "applied"
    ref = weakref.ref(child)
    del child
    history.close()
    gc.collect()
    assert ref() is None


def atomic_membership() -> None:
    root = Roster()
    ports = root.ports
    ports.put_all([("a", 1), ("b", None), ("c", 3)])
    root.tags.add("before")
    root.stages.add_all(["a", "b"])
    first, second = Member(), Member()
    root.members.add(first)
    root.members.add(second)
    root.selected.add(first)
    root.queue.add(first)
    left, right, item = Bin(), Bin(), Part()
    root.bins.add(left)
    root.bins.add(right)
    left.items.add(item)
    events: list[vmf.ModelChange] = []
    batches: list[vmf.EditBatch] = []
    root.vmf_changes.add_listener(events.append)
    root.vmf_changes.after_edit(batches.append)

    def edit() -> None:
        ports.remove("b")
        ports.put("d", 4)
        root.tags.add("after")
        root.stages.add("c")
        root.selected.add(second)
        root.queue.add(second)
        right.items.add(item)
        assert item.bin is right and len(root.selected) == 2 and not events

    cancel = RuntimeError("cancel")
    with vmf.UndoHistory.open(root) as history, vmf.ChangeRecorder.open(root) as recorder:
        try:
            with root.vmf_changes.atomic_edit():
                ports.put("a", 17)
                root.tags.remove("before")
                edit()
                ports.clear()
                root.tags.clear()
                root.queue.clear()
                raise cancel
        except RuntimeError as err:
            assert err is cancel
        assert ports is root.ports and list(ports.items()) == [("a", 1), ("b", None), ("c", 3)]
        assert list(root.tags) == ["before"] and list(root.stages) == ["a", "b"] and item.bin is left
        assert left.items.contains(item) and list(root.queue) == [first] and not root.selected.contains(second)
        assert not events and not batches and not recorder.changes and not history.can_undo
        root.vmf_changes.atomic_edit(edit)
        assert len(batches) == 1 and events
        assert history.undo() == "applied" and not history.can_undo and item.bin is left
        assert "b" in ports and "d" not in ports and "after" not in root.tags and len(root.stages) == 2
        assert len(root.queue) == 1 and not root.selected.contains(second)
        assert history.redo() == "applied" and item.bin is right and root.selected.contains(second)


def atomic_keys() -> None:
    root, left, right = Inventory(), Stock(), Stock()
    root.stores.add(left)
    root.stores.add(right)
    one, two = Product(sku="a"), Product(sku="b")
    left.items.add(one)
    left.items.add(two)
    right.items.add(Product(sku="c"))
    x, y, z = Item(), Item(), Item()
    first, second = Binding(target=x), Binding(target=y)
    left.bindings.add(first)
    left.bindings.add(second)
    positive, negative, nan = Rate(), Rate(code=-0.0), Rate(code=float("nan"))
    root.rates.add(positive)
    root.rates.add(nan)
    events, batches = [], []
    root.vmf_changes.add_listener(events.append)
    root.vmf_changes.after_edit(batches.append)

    def edit() -> None:
        one.sku = "new"
        right.items.add(one)
        first.target = z
        root.rates.add(negative)
        assert one.stock is right and right.find_items_by_sku("new") is one
        assert left.find_bindings_by_target(x) is None and left.find_bindings_by_target(z) is first
        assert root.find_rates_by_code(-0.0) is negative and root.find_rates_by_code(0) is positive
        assert not events and not batches

    def restored() -> None:
        assert one.stock is left and left.items[0] is one and left.items[1] is two
        assert left.find_items_by_sku("a") is one and len(right.items) == 1
        assert left.find_bindings_by_target(x) is first and left.find_bindings_by_target(y) is second
        assert root.find_rates_by_code(-0.0) is None and root.find_rates_by_code(float("nan")) is nan

    def move() -> None:
        two.sku = "c"
        right.items.add(two)

    with vmf.UndoHistory.open(root) as history, vmf.ChangeRecorder.open(root) as recorder:
        for invalid in (
            lambda: setattr(one, "sku", "c"), lambda: setattr(one, "sku", None), lambda: setattr(first, "target", y),
            lambda: left.items.add(Product(sku="b")), lambda: right.items.add(Product()), move,
            lambda: setattr(negative, "code", 0.0), lambda: setattr(negative, "code", float("nan")),
        ):
            try:
                with root.vmf_changes.atomic_edit():
                    edit()
                    invalid()
                raise AssertionError("Invalid key accepted")
            except (TypeError, ValueError) as error:
                assert "keyed entry" in str(error) or "already has this" in str(error)
            restored()
            assert not history.can_undo and not events and not batches and not recorder.changes
        root.vmf_changes.atomic_edit(edit)
        assert len(batches) == 1 and history.undo() == "applied" and not history.can_undo
        restored()
        assert history.redo() == "applied" and one.stock is right and first.target is z

    def reassign() -> None:
        one.sku = "free"
        one.stock = left

    saved = vmf.ChangeRecorder.capture(root, lambda: root.vmf_changes.atomic_edit(reassign))
    assert saved.can_undo
    right.items.add(Product(sku="new"))
    assert not saved.can_undo
    events.clear()
    try:
        saved.undo()
        raise AssertionError("Stale undo accepted")
    except ValueError as error:
        assert str(error) == "Stale model edit."
    assert not events and one.stock is left and left.find_items_by_sku("free") is one


def atomic_opposites() -> None:
    root = Directory()
    a, b, c, d = Partner(), Partner(), Partner(), Partner()
    for person in (a, b, c, d):
        root.people.add(person)
    a.partner = b
    c.partner = d
    source, other = EntityOneB(), EntityOneB()
    old, new = EntityTwoB(), EntityTwoB()
    root.sources.add(source)
    root.sources.add(other)
    root.targets.add(old)
    root.targets.add(new)
    source.ref = old
    other.ref = old
    left, right = EntityOneC(), EntityTwoC()
    root.left.add(left)
    root.right.add(right)
    outsider, linked = Partner(), Partner()
    root.people.add(linked)
    linked.partner = outsider
    seen: list[vmf.ModelChange] = []
    batches: list[vmf.EditBatch] = []
    root.vmf_changes.add_listener(seen.append)
    root.vmf_changes.after_edit(batches.append)
    cancel = RuntimeError("cancel")

    def edit() -> None:
        a.partner = c
        assert b.partner is None and d.partner is None and c.partner is a
        b.partner = d
        source.ref = new
        left.refs.add(right)
        assert new.refs[0] is source and old.refs[0] is other and right.refs[0] is left and not seen

    def restored() -> None:
        assert a.partner is b and b.partner is a and c.partner is d and d.partner is c
        assert source.ref is old and old.refs[0] is source and not new.refs
        assert not left.refs and not right.refs

    with vmf.UndoHistory.open(root) as history:
        try:
            with root.vmf_changes.atomic_edit():
                edit()
                raise cancel
        except RuntimeError as err:
            assert err is cancel
        restored()
        for external in (outsider, linked):
            try:
                with root.vmf_changes.atomic_edit():
                    a.partner = external
                raise AssertionError("Cross-root link accepted")
            except ValueError as err:
                assert "atomic root" in str(err)
            restored()
        assert linked.partner is outsider and outsider.partner is linked and not seen and not batches and not history.can_undo
        root.vmf_changes.atomic_edit(edit)
        assert len(batches) == 1 and seen
        assert history.undo() == "applied" and not history.can_undo
        restored()
        assert history.redo() == "applied" and a.partner is c and b.partner is d and source.ref is new and right.refs[0] is left

    with vmf.ChangeRecorder.open(root) as recorder:
        with root.vmf_changes.atomic_edit():
            a.partner = None
        release = recorder.publish_transaction()
    assert release.can_undo
    newcomer = Partner()
    newcomer.partner = c
    assert not release.can_undo and c.partner is newcomer and a.partner is None

    roster, member, team = Roster(), Member(), Team()
    roster.teams.add(team)
    second_team = Team()
    roster.teams.add(second_team)
    roster.members.add(member)
    with vmf.UndoHistory.open(roster) as h:
        try:
            with roster.vmf_changes.atomic_edit():
                team.members.add(Member())
            raise AssertionError("Cross-root set accepted")
        except ValueError as err:
            assert "atomic root" in str(err)
        try:
            with roster.vmf_changes.atomic_edit():
                team.members.add(member)
                assert member.teams[0] is team
                raise cancel
        except RuntimeError as err:
            assert err is cancel
        assert not team.members and not member.teams and not h.can_undo
        with roster.vmf_changes.atomic_edit():
            member.teams.add(team)
        assert team.members.contains(member)
        assert h.undo() == "applied" and not team.members and not member.teams
        assert h.redo() == "applied" and team.members.contains(member)
        with roster.vmf_changes.atomic_edit():
            member.teams.remove_at(0)
            second_team.members.add(member)
        assert h.undo() == "applied" and member.teams[0] is team
        assert h.redo() == "applied" and member.teams[0] is second_team


def list_minima() -> None:
    book, left, right = Workbook(), Sheet(), Sheet()
    book.sheets.add(left)
    book.sheets.add(right)
    columns, rows = left.columns, left.rows
    a, b = Row(label="A"), Row(label="B")
    columns.add("Title")
    rows.add(a)
    rows.add(b)
    right.columns.add("Title")
    right.rows.add(Row())
    right.rows.add(Row())
    changes = book.vmf_changes
    with vmf.UndoHistory.open(book) as history:
        with changes.atomic_edit():
            columns.clear()
            rows.clear()
            columns.add("Name")
            rows.add(b)
            rows.add(a)
            book.require_valid()
        assert history.undo() == "applied" and not history.can_undo
        assert list(columns) == ["Title"] and len(rows) == 2 and rows[0] is a and rows[1] is b

        events: list[str] = []
        changes.add_listener(lambda c: events.append(c.property))
        changes.after_edit(lambda _: events.append("batch"))
        with vmf.ChangeRecorder.open(book) as recorder:
            try:
                with changes.atomic_edit():
                    columns.clear()
                    a.sheet = right
                    book.require_valid()
                raise AssertionError("Undersized lists accepted")
            except vmf.ModelValidationError as error:
                assert len(error.issues) == 2
            assert not events and not recorder.changes and not history.can_undo and history.can_redo
            assert list(columns) == ["Title"] and len(rows) == 2 and rows[0] is a and rows[1] is b
            assert a.sheet is left and b.sheet is left and len(right.rows) == 2
        assert history.redo() == "applied" and not history.can_redo
        assert list(columns) == ["Name"] and len(rows) == 2 and rows[0] is b and rows[1] is a
        assert a.sheet is left and b.sheet is left

        with changes.atomic_edit():
            columns.clear()
        assert not columns and len(book.validate()) == 1


def atomic_moves() -> None:
    try:
        with Catalog().vmf_changes.atomic_edit():
            raise AssertionError("Unsupported root entered the body")
    except RuntimeError as error:
        assert "supported generated" in str(error)
    root, left, right, child = Node(), Node(), Node(), Node(name="Draft")
    root.children.add(left)
    root.children.add(right)
    child.parent = left
    batches: list[vmf.EditBatch] = []
    observed: list[str] = []
    root.vmf_changes.after_edit(batches.append)
    left.vmf_changes.add_listener(lambda e: observed.append("left:" + str(child.name)) if e.property == "name" else None)
    right.vmf_changes.add_listener(lambda e: observed.append("right:" + str(child.name)) if e.property == "name" else None)
    with vmf.UndoHistory.open(root) as history:
        with root.vmf_changes.atomic_edit():
            child.name = "Moving"
            child.parent = right
            with root.vmf_changes.atomic_edit():
                child.name = "Moved"
            assert not batches and not observed
        assert observed == ["left:Moved", "right:Moved"] and len(batches) == 1
        assert history.undo() == "applied" and not history.can_undo
        assert child.parent is left and child.name == "Draft"
        assert history.redo() == "applied" and child.parent is right and child.name == "Moved"
    last = Box()
    inner = Box(inner=last)
    outer = Box(inner=inner)
    with vmf.UndoHistory.open(outer) as history:
        try:
            with outer.vmf_changes.atomic_edit():
                outer.inner = last
                raise RuntimeError("cancel")
        except RuntimeError as error:
            assert str(error) == "cancel"
        assert last.outer is inner and inner.outer is outer and not history.can_undo
        with outer.vmf_changes.atomic_edit():
            outer.inner = last
        assert last.outer is outer and inner.outer is None
        assert history.undo() == "applied" and inner.inner is last and outer.inner is inner


def failed_move() -> None:
    root, left, right, child = Node(), Node(), Node(), Node(name="Draft")
    root.children.add(left)
    root.children.add(right)
    original = left.children
    for item in (Node(), child, Node()):
        original.add(item)
    changes = root.vmf_changes
    batches: list[vmf.EditBatch] = []
    moves: list[int] = []
    left.vmf_changes.add_listener(lambda _: moves.append(len(original)), "local")
    changes.after_edit(batches.append)
    error = RuntimeError("cancel")

    def move() -> None:
        child.name = "Moved"
        child.parent = right
        assert child.parent is right and right.children[0] is child and not batches
        raise error

    with vmf.UndoHistory.open(root) as history, vmf.ChangeRecorder.open(root) as recorder:
        try:
            with changes.atomic_edit():
                move()
        except RuntimeError as caught:
            assert caught is error
        assert not moves and not batches and not history.can_undo and not recorder.changes
        assert child.parent is left and original[1] is child and child.name == "Draft"
        try:
            changes.edit(move)
        except RuntimeError as caught:
            assert caught is error
        assert moves == [2] and len(batches) == 1 and batches[0].failure is error
        assert child.parent is right and child.name == "Moved"
        assert history.undo() == "applied" and not history.can_undo and moves == [2, 3]
        assert child.parent is left and original[1] is child and child.name == "Draft"
        assert history.redo() == "applied" and child.parent is right and child.name == "Moved"
        assert len(batches) == 3


def deferred_capture() -> None:
    root, other, child = ListModel(), ListModel(), ListChild()
    child.parent = root
    child.name = "Draft"

    def detach() -> None:
        child.name = "Published"
        root.children.remove_at(0)

    with vmf.UndoHistory.open(root) as history, vmf.ChangeRecorder.open(root) as recorder, \
            vmf.ChangeRecorder.open(other) as unrelated:
        try:
            with other.vmf_changes.atomic_edit():
                detach()
                raise RuntimeError("rollback")
        except RuntimeError as error:
            assert str(error) == "rollback"
        assert not history.can_undo and not recorder.changes and child.parent is root
        other.vmf_changes.atomic_edit(detach)
        assert not unrelated.changes
        assert sum(c.property == "name" for c in recorder.changes) == 1
        recorder.clear()
        assert history.undo() == "applied" and child.parent is root and child.name == "Draft"
        recorder.clear()
        assert history.redo() == "applied" and child.parent is None
        saved = recorder.publish_transaction()
    saved.undo()
    assert root.children[0] is child and child.name == "Draft"
    root.children.add(ListChild())
    move = vmf.ChangeRecorder.capture(root, lambda: root.children.move(0, 1))
    move.undo()
    move.redo()
    assert root.children[1] is child


def replay_across_parents() -> None:
    root, left, right, child = Node(), Node(), Node(), Node()
    root.children.add(left)
    root.children.add(right)
    left.children.add(child)
    child.name = "old"
    rename = vmf.ChangeRecorder.capture(child, lambda: setattr(child, "name", "new"))

    def move_and_rename() -> None:
        rename.undo()
        right.children.add(child)
        rename.redo()

    sequence = vmf.ChangeRecorder.capture(root, move_and_rename)
    with vmf.ChangeRecorder.open(left) as a, vmf.ChangeRecorder.open(right) as b:
        sequence.undo()
        assert [c.new_value for c in a.changes if c.property == "name"] == ["new"]
        assert [c.new_value for c in b.changes if c.property == "name"] == ["old"]


def sessions() -> None:
    root = ListModel()
    root.name = "start"
    def modify() -> None:
        root.name = "one"
        root.name = "two"

    with vmf.UndoHistory.open(root, 2) as history:
        try:
            vmf.UndoHistory.open(root)
        except RuntimeError:
            pass
        else:
            raise AssertionError("Only one undo owner per root")
        with root.vmf_changes.atomic_edit():
            try:
                vmf.ChangeRecorder.capture(root, modify)
            except RuntimeError:
                assert root.name == "start"
            else:
                raise AssertionError("A capture cannot finish before atomic delivery")
        with vmf.ChangeRecorder.open(root) as recorder:
            tx = vmf.ChangeRecorder.capture(root, modify)
            assert history.undo() == "applied" and root.name == "one"
            assert len(recorder.changes) == len(recorder.publish_transaction().changes) == 3
            assert not recorder.publish_transaction().changes and len(recorder.transactions) == 1
        assert history.redo() == "applied"
    with vmf.UndoHistory.open(root) as fresh:
        history.close()
        assert not fresh.can_undo
        tx.undo()
        assert root.name == "start" and fresh.can_undo
    tx.redo()
    assert root.name == "two"
    # Retaining disposed sessions must not retain the document.
    ref = weakref.ref(root)
    del tx, root
    gc.collect()
    assert ref() is None


def queries() -> None:
    q.install_model_bindings(bindings)
    panel, reading = q.Panel(), q.Reading()
    panel.readings.add(reading)
    method = vmf.model_type_of(reading).method("doubled")
    events = []
    panel.vmf_changes.add_listener(events.append)
    with vmf.UndoHistory.open(panel) as history:
        for count in (-1, -2, 3):
            try:
                with panel.vmf_changes.atomic_edit():
                    reading.count = count
                    assert reading.doubled() == method.invoke(reading) == 6
                    raise ValueError("abort")
            except RuntimeError as error:
                assert count < 0 and "delegated query" in str(error)
            except ValueError as error:
                assert count == 3 and str(error) == "abort"
            assert reading.count == 0 and not list(reading.notes) and not events and not history.can_undo
        with panel.vmf_changes.atomic_edit():
            reading.count = 3
        assert len(events) == 1 and reading.doubled() == 6
        assert history.undo() == "applied" and reading.doubled() == 0
        assert history.redo() == "applied" and reading.doubled() == 6
    square, other = q.Square(), q.Counter()
    with square.vmf_changes.atomic_edit():
        square.name = "A"
        assert square.describe() == "shape A"

    def body():
        raise AssertionError("entered an ineligible body")

    for action in (
        lambda: reading.replace_behavior(reading),
        lambda: panel.vmf_changes.atomic_edit(lambda: vmf.replace_behavior(other, replacements["AlternativeCounter"]())),
        lambda: q.Gallery().vmf_changes.atomic_edit(body),
        lambda: q.Tile().vmf_changes.atomic_edit(body),
        lambda: other.vmf_changes.atomic_edit(body),
    ):
        try:
            action()
        except RuntimeError:
            pass
        else:
            raise AssertionError("unsafe binding")
        assert reading.doubled() == 6 and other.add(1) == 6


def observe_new_child() -> None:
    for first in (True, False):
        old, child = Box(), Box(name="before")
        owner = Box(inner=old)

        def listen(event):
            if not event.is_replay and event.property == "inner" and owner.inner is child:
                child.name = "during"

        if first:
            owner.vmf_changes.add_listener(listen, "local")
        with vmf.UndoHistory.open(owner) as h:
            if not first:
                owner.vmf_changes.add_listener(listen, "local")
            with owner.vmf_changes.edit():
                owner.inner = child
            assert child.name == "during" and h.undo() == "applied" and owner.inner is old
            assert child.name == "before" and child.outer is None
            assert h.redo() == "applied" and owner.inner is child
            assert child.outer is owner and child.name == "during"


def maintained_slot(atomic: bool) -> None:
    owner, a, b = Box(), Box(), Box()
    changes = owner.vmf_changes
    calls, events = [], []
    abort = ValueError("cancel")

    def observe(event):
        if not event.is_replay:
            assert owner.inner is None or owner.inner.name == "ready"
            events.append(event.property)

    def update(event):
        old, new = event.old_value, event.new_value
        assert event.source is owner and event.property == "inner" and owner.inner is new
        assert old is None or old.outer is None
        assert new is None or new.outer is owner
        calls.extend((old, new))
        owner.name = "empty" if new is None else "full"
        if new is not None:
            new.name = "ready"
        if new is b and old is None:
            raise abort

    changes.add_listener(observe)
    try:
        changes.maintain("outer", update)
    except ValueError:
        pass
    else:
        raise AssertionError("Container accepted")
    changes.maintain("inner", update)
    with vmf.UndoHistory.open(owner) as h, vmf.ChangeRecorder.open(owner) as r:
        if atomic:
            for caught in (True, False):
                try:
                    with changes.atomic_edit():
                        if caught:
                            try:
                                owner.inner = b
                            except ValueError as error:
                                assert error is abort
                        else:
                            owner.inner = a
                            raise abort
                except ValueError as error:
                    assert error is abort
                else:
                    raise AssertionError("Missing rollback")
                assert owner.inner is owner.name is a.outer is b.outer is None
                assert a.name is b.name is None and not events and not r.changes and not h.can_undo
                calls.clear()
        b.name = "ready"
        with changes.atomic_edit() if atomic else changes.edit():
            owner.inner = a
            assert owner.name == "full" and a.name == b.name
            owner.inner = a
            owner.inner = b
            owner.inner = None
            assert owner.name == "empty" and (not events) == atomic
        assert len(calls) == 6 and all(x is y for x, y in zip(calls, (None, a, a, b, b, None)))
        assert events and len(r.changes) == 3
        assert h.undo() == "applied" and not h.can_undo and owner.name is a.name is None
        assert h.redo() == "applied" and owner.name == "empty" and a.name == "ready"
        assert len(calls) == 6 and a.outer is b.outer is None
        try:
            with changes.edit():
                owner.inner = b
        except ValueError as error:
            assert error is abort
        else:
            raise AssertionError("Missing live rule failure")
        assert owner.inner is b and b.outer is owner and owner.name == "full"
        assert h.undo() == "applied" and owner.inner is None and owner.name == "empty"


def slot_transfer() -> None:
    child, equal = Section(), Section()
    x, y = Document(main=child), Document(main=equal)
    order = []

    def source(event):
        assert x.main is None and y.main is child
        x.title = "moved"
        order.append("source")

    def destination(event):
        assert x.main is None and event.old_value is (child if y.main is None else equal)
        order.append("remove" if y.main is None else "destination")

    x.vmf_changes.maintain("main", source)
    y.vmf_changes.maintain("main", destination)
    with y.vmf_changes.edit():
        y.main = child
    with y.vmf_changes.atomic_edit():
        y.sections.add(child)
    assert y.main is None and y.sections[0] is child and x.title == "moved"
    assert order == ["source", "destination", "remove"]

    doc, section = Document(), Section()
    doc.sections.add(section)

    def update(event):
        assert not len(doc.sections)
        section.name = "front"

    doc.vmf_changes.maintain("main", update)
    with vmf.UndoHistory.open(doc) as h, vmf.ChangeRecorder.open(doc) as r:
        with doc.vmf_changes.atomic_edit():
            doc.main = section
        assert len(r.changes) == 1 and section.name == "front"
        assert h.undo() == "applied" and doc.main is None
        assert doc.sections[0] is section and section.name is None
        assert h.redo() == "applied" and doc.main is section


def maintenance() -> None:
    doc = q.Reading()
    changes = doc.vmf_changes
    doc.notes.add_all(["a", "b", "c", "d"])
    doc.spellings.add_all(["A", "B", "C", "D"])
    events, calls, batches = [], [], []
    abort = ValueError("cancel")

    def observe(change):
        assert len(doc.notes) == len(doc.spellings) and doc.key == (doc.name.strip() if doc.name else None)
        events.append(change.property)

    changes.add_listener(observe)
    changes.after_edit(batches.append)

    def update(_):
        doc.key = doc.name.strip()
        if doc.key == "bad":
            raise abort

    def splice(change):
        calls.append(change.values[0])
        doc.spellings.remove_at(change.indices[0])

    changes.maintain("name", update)
    off = changes.maintain("notes", splice)
    with vmf.UndoHistory.open(doc) as h, vmf.ChangeRecorder.open(doc) as r:
        doc.name = " First "
        assert doc.key == "First" and events == ["name", "key"]
        assert h.undo() == "applied" and not h.can_undo and doc.key is None
        events.clear()
        batches.clear()
        r.clear()
        for from_rule in (True, False):
            try:
                with changes.atomic_edit():
                    doc.notes.remove_at(1)
                    doc.name = "bad" if from_rule else " ok "
                    if not from_rule:
                        raise abort
            except ValueError as error:
                assert error is abort
            else:
                raise AssertionError("Missing rollback")
            assert not events and not batches and not r.changes and not h.can_undo and h.can_redo
            assert doc.name is None and doc.key is None and len(doc.notes) == len(doc.spellings) == 4
        calls.clear()
        with changes.atomic_edit():
            doc.notes.remove_at(1)
            assert list(doc.spellings)[1] == "C"
            with changes.atomic_edit():
                doc.notes.remove_at(1)
            assert not events and list(doc.spellings) == ["A", "D"]
        assert events == ["notes", "spellings", "notes", "spellings"] and len(batches) == 1
        saved = r.publish_transaction()
        assert h.undo() == "applied" and not h.can_undo and len(doc.spellings) == 4
        assert h.redo() == "applied" and list(doc.spellings) == ["A", "D"]
        assert len(r.changes) == 6 and len(saved.changes) == 2
        saved.undo()
        assert len(doc.spellings) == len(doc.notes) == 4
        saved.redo()
        assert list(doc.spellings) == ["A", "D"] and calls == ["b", "c"]
        off()
    try:
        with changes.atomic_edit():
            try:
                doc.name = "bad"
            except ValueError as error:
                assert error is abort
    except ValueError as error:
        assert error is abort and doc.key is None
    else:
        raise AssertionError("swallowed rule failure committed")
    changes.maintain("key", lambda _: setattr(doc, "name", "cycle"))
    try:
        with changes.atomic_edit():
            doc.name = " new "
    except RuntimeError as error:
        assert "Cyclic" in str(error) and doc.name is None and doc.key is None
    else:
        raise AssertionError("cycle")


def maintained_children() -> None:
    root, child, abort = q.Panel(), q.Reading(), ValueError("cancel")
    child.vmf_changes.maintain("name", lambda _: setattr(child, "key", child.name.strip()))

    def maintain(_):
        if not len(root.readings):
            root.metadata.remove_at(0)
        else:
            spelling = q.Reading()
            spelling.name = "literal"
            root.metadata.add(spelling)

    def fail(_):
        raise abort

    root.vmf_changes.maintain("readings", maintain)
    with vmf.UndoHistory.open(root) as h:
        off = root.vmf_changes.add_listener(fail)
        try:
            with root.vmf_changes.atomic_edit():
                root.readings.add(child)
                child.name = " next "
        except ValueError as error:
            assert error is abort
        else:
            raise AssertionError("Missing listener failure")
        off()
        original = list(root.metadata)[0]
        assert child.key == "next" and original.name == "literal"
        try:
            with root.vmf_changes.atomic_edit():
                root.readings.remove_at(0)
                raise abort
        except ValueError as error:
            assert error is abort
        else:
            raise AssertionError("Missing rollback")
        assert list(root.readings)[0] is child and list(root.metadata)[0] is original
        assert h.undo() == "applied" and not h.can_undo and child.key is None
        assert not len(root.readings) and not len(root.metadata)
        assert h.redo() == "applied" and list(root.metadata)[0] is original
        assert child.key == "next" and original.name == "literal"


def outside_owner() -> None:
    root, other, foreign = q.Panel(), q.Panel(), q.Reading()
    other.readings.add(foreign)
    root.vmf_changes.maintain("readings", lambda _: root.metadata.add(foreign))
    try:
        with root.vmf_changes.atomic_edit():
            root.readings.add(q.Reading())
    except RuntimeError as error:
        assert "subtree" in str(error)
        assert not len(root.readings) and not len(root.metadata) and other.readings[0] is foreign
    else:
        raise AssertionError("Rule changed a different owner")


outside_owner()

maintained_children()

maintenance()
observe_new_child()
maintained_slot(False)
maintained_slot(True)
slot_transfer()

queries()

edit_api()
atomic_membership()
atomic_keys()
atomic_opposites()
list_minima()
atomic_moves()
failed_move()
deferred_capture()
replay_across_parents()
release_steps()
sessions()
live_history()
move()
causal(False)
causal(True)
subscriptions()
atomic()
failures()
