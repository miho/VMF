import json
from unittest import TestCase

from probe.board.model import Board, Card, ModelSnapshot
from vmf_runtime import Journal, JournalRecorder, ModelValidationError, UndoHistory


def run(directory, mode):
    root = Board(id="root", title="Draft")
    journal = Journal(ModelSnapshot.registry, "Board", 1, "start")
    if mode == "reject":
        for path in directory.iterdir():
            with TestCase().assertRaises(ValueError, msg=path.name):
                if path.suffix == ".pb":
                    journal.replay_protobuf(root, 0, path.read_bytes())
                else:
                    journal.replay(root, 0, path.read_text(encoding="utf-8"))
            assert not len(root.cards)
        return
    if mode == "read":
        for extension in ("json", "pb"):
            current = root
            for i in range(4):
                path = directory / f"{i}.{extension}"
                if extension == "pb":
                    current, _ = journal.replay_protobuf(current, i, path.read_bytes())
                else:
                    current, _ = journal.replay(current, i, path.read_text(encoding="utf-8"))
                a = next(c for c in current.cards if c.id == "a")
                assert len(current.cards) == (1 if i == 2 else 2)
                assert a.tags.contains("ready" if i else "draft")
                assert a.votes[""] == (3 if i else None)
                assert a.labels[-1] == ("new" if i else "old")
                assert (a.next is None if i else a.next.previous is a)
        return
    with JournalRecorder.open(root, journal) as rec, UndoHistory.open(root) as history:
        def save(index):
            path = directory / f"{index}.{mode}"
            if mode == "pb":
                path.write_bytes(rec.publish_segment_protobuf())
            else:
                path.write_text(rec.publish_segment(), encoding="utf-8")

        a, b = Card(id="a"), Card(id="b")
        a.votes[""] = None
        a.votes["tail"] = 7
        a.labels[-1] = "old"
        a.tags.add("draft")
        with TestCase().assertRaises(ModelValidationError) as error, root.vmf_changes.atomic_edit():
            root.cards.add(a)
            root.title = ""
            root.require_valid()
        assert error.exception.issues and not len(root.cards) and root.title == "Draft"
        assert not history.can_undo and not rec.publish_segment()
        with root.vmf_changes.atomic_edit():
            root.cards.add(a)
            root.cards.add(b)
            a.next = b
            root.require_valid()
        assert rec.publish_frame()
        save(0)
        with root.vmf_changes.atomic_edit():
            a.votes[""] = 3
            a.labels[-1] = "new"
            a.tags.add("ready")
            a.next = None
        a.votes.remove("")
        assert history.undo() == "applied"
        assert list(a.votes.items()) == [("", 3), ("tail", 7)]
        save(1)
        root.cards.remove(b)
        save(2)
        assert history.undo() == "applied"
        save(3)
        assert not rec.publish_segment() and not json.loads(rec.finish())["transactions"]
