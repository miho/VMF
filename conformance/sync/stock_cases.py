"""Shared adversarial and compatibility cases for V1 journal replay on generated Stock graphs."""
from copy import deepcopy
import json

from probe.stock.model import Bin, Binding, Item, ModelSnapshot, Stock
from vmf_runtime import Journal, JournalConflict


def ref(key):
    return {"kind": "REFERENCE", "text": key}


def string(text):
    return {"kind": "STRING", "text": text}


def creation(kind, key, **properties):
    return {"type": f"probe.stock.{kind}", "id": key, "properties": dict(id=[string(key)], **properties)}


def stock_cases():
    # The checkpoint already owns i0 in b0. Insert b1 with both scalar and object keys.
    items = [ref(f"i{i}") for i in range(1, 4)]
    labels = [string(value) for value in "ABC"]
    parent = creation("Bin", "b1", items=items, labels=labels, picks=items.copy(), featured=[ref("f")],
                      bindings=[ref("binding")])
    children = [creation("Item", key, sku=[string(key)]) for key in ("i1", "i2", "i3", "f")]
    binding = creation("Binding", "binding", target=[ref("i1")])
    attach = dict(kind="LIST_ADD", target="root", property="bins", indices=[1],
                  before=[], after=[ref("b1")], created=[parent, *children, binding])

    def document(*ops):
        return json.dumps(dict(format="vmf-journal", version=1, model=dict(id="Stock", version=1), root="root",
                               base=dict(checkpoint="base", sequence=0), transactions=[dict(sequence=1, operations=ops)]))

    def replacement(field, source, indices):
        before = [source[i] for i in indices]
        return dict(kind="LIST_SET", target="b1", property=field, indices=indices,
                    before=before, after=before[::-1], created=[])

    def swap(indices):
        return [replacement(key, values, indices) for key, values in
                (("items", items), ("picks", items), ("labels", labels))]

    valid = {"parent first": document(attach), "children first": document(dict(attach, created=attach["created"][::-1])),
             "adjacent": document(attach, *swap([0, 1])), "sparse": document(attach, *swap([0, 2]))}
    invalid = {}

    def alter(label, key, values):
        changed = deepcopy(attach)
        changed["created"][0]["properties"][key] = values
        invalid[label] = document(changed)

    for key, values in (("labels", labels), ("items", items), ("picks", items)):
        alter("duplicate " + key, key, [*values, values[0]])
        invalid["invalid swap " + key] = document(attach, dict(replacement(key, values, [0, 2]),
                                                               after=[values[0], values[1]]))
    alter("steal child", "items", [*items, ref("i0")])
    alter("two parents", "items", [*items, ref("f")])
    # Keep every creation reachable, even when testing slot theft.
    stolen = deepcopy(attach)
    stolen["created"][0]["properties"]["featured"] = [ref("i0")]
    stolen["created"] = [entry for entry in stolen["created"] if entry["id"] != "f"]
    invalid["steal into slot"] = document(stolen)
    invalid["implicit move"] = document(attach, dict(kind="LIST_ADD", target="b1", property="items",
                                                      before=[], after=[ref("i0")], indices=[3], created=[]))
    return {"valid": valid, "invalid": invalid}


def verify_stock(cases, peer):
    base = Stock(id="root", bins=[Bin(id="b0", items=[Item(id="i0", sku="i0")])])
    journal = Journal[Stock](ModelSnapshot.registry, "Stock", 1, "base")
    for label, document in cases["valid"].items():
        model, sequence = journal.replay(base, 0, document)
        b = model.bins[1]
        assert sequence == 1 and b.stock is model and b.featured.display is b
        order = {"adjacent": "213", "sparse": "321"}.get(label, "123")
        assert [x.id for x in b.items] == ["i" + i for i in order]
        assert [x.id for x in b.picks] == [x.id for x in b.items]
        assert list(b.labels) == ["ABC"[int(i) - 1] for i in order]
        assert all(x.bin is b and b.items.find_by_key(x.sku) is x for x in b.items)
        assert b.bindings.find_by_key(b.items.find_by_key("i1")) is b.bindings[0]
    for label, document in cases["invalid"].items():
        try:
            journal.replay(base, 0, document)
        except ValueError as exc:
            assert not isinstance(exc, JournalConflict), label
        else:
            raise AssertionError(f"Accepted {label}")

    def edit(stock):
        item = Item(id="i1", sku="i1")
        b = Bin(id="b1", items=[item], bindings=[Binding(id="bind", target=item)])
        stock.bins.add(b)
        b.featured = Item(id="f", sku="f")
        b.featured = None
        b.items.add(stock.bins[0].items[0])
        b.items.set(1, Item(id="i2", sku="i2"))
        b.items.remove_at(1)

    local = journal.record_frame(base, 0, edit)
    assert json.loads(local) == json.loads(peer)
    operations = json.loads(local)["transactions"][0]["operations"]
    assert [op["property"] for op in operations] == ["bins", "featured", "featured", "items", "items", "items", "items"]
    result, _ = journal.replay(base, 0, peer)
    assert not result.bins[0].items and result.bins[1].items[0].bin is result.bins[1]
    assert len(base.bins) == 1 and base.bins[0].items[0].id == "i0"
    print("Both readers verified keyed creation, derived containers, moves and unique list permutations.")
