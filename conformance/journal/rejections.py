from copy import deepcopy
import json


def rejection_cases(reference):
    """Derive invalid texts and valid but conflicting edits from a real Panel recording."""
    conflicts = []
    text = json.dumps(reference)
    documents = [text.replace('"version": 1', '"version": 1, "version": 1', 1)]
    documents.append(text.replace('"indices": [1]', '"indices": [-0]', 1))
    for token in ("-0", "0e0", "0.0", "NaN", "9007199254740992"):
        documents.append(text.replace('"sequence": 0', f'"sequence": {token}', 1))

    def change(path, value, *, conflict=False):
        doc = deepcopy(reference)
        current = doc
        for key in path[:-1]:
            current = current[key]
        current[path[-1]] = value
        (conflicts if conflict else documents).append(json.dumps(doc))

    for path, value in [(("format",), "snapshot"), (("version",), 2), (("version",), True),
                        (("model", "id"), 123), (("model", "id"), ""), (("model", "version"), True),
                        (("model", "version"), 0), (("model", "version"), 2**31), (("root",), ""),
                        (("base", "checkpoint"), None), (("base", "sequence"), "zero"),
                        (("transactions", 0, "sequence"), 2), (("transactions", 0, "operations"), [])]:
        change(path, value)
    for path, value in [(("model", "id"), "Other"), (("model", "version"), 2), (("root",), "other"),
                        (("base", "checkpoint"), "other")]:
        change(path, value, conflict=True)
    # A stale base is a conflict only when the journal is internally consecutive.
    change(("base", "sequence"), 1)
    stale = deepcopy(reference)
    stale["base"]["sequence"] = 1
    stale["transactions"][0]["sequence"] = 2
    conflicts.append(json.dumps(stale))
    operations = reference["transactions"][0]["operations"]
    attach, edit = operations
    creation = attach["created"][0]
    change(("transactions", 0, "operations", 0, "created", 0, "properties"),
           {"id": creation["properties"]["id"]})
    for path, value in [((0, "kind"), "PATCH"), ((0, "indices"), [-1]), ((0, "indices"), [2]),
                        ((0, "indices"), [1, 1]), ((0, "after"), []), ((0, "created", 0, "id"), "gauge-0"),
                        ((0, "created", 0, "type"), "unknown"), ((0, "created", 0, "properties"), {}),
                        ((0, "after", 0, "text"), "unknown"), ((0, "after", 0, "text"), "gauge-0"),
                        ((0, "created"), attach["created"] * 2), ((1, "target"), "unknown"),
                        ((1, "property"), "level_mm"), ((1, "after", 0, "kind"), "STRING"),
                        ((1, "after", 0, "text"), "3.45"), ((1, "before", 0), 42),
                        ((1, "before", 0), {"kind": "BOGUS", "text": 123}),
                        ((1, "before", 0, "kind"), "STRING"), ((1, "before", 0, "text"), "0.75")]:
        change(("transactions", 0, "operations") + path, value)
    repeated = dict(attach, created=[], after=[{"kind": "REFERENCE", "text": "gauge-0"}])
    change(("transactions", 0, "operations"), [repeated])
    change(("transactions", 0, "operations", 1, "before", 0, "text"), "0x0.0p0", conflict=True)
    change(("transactions",), [*reference["transactions"], {"sequence": 2, "operations": [edit]}], conflict=True)
    return {"malformed": documents, "conflicts": conflicts}
