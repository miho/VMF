"""Check logical identities, reselection of overrides and applied generic descriptors."""
from typing import TYPE_CHECKING

from eu.mihosoft.vmf.portable.documents.model import Section, Tool
from eu.mihosoft.vmf.portable.generics.model import Counters, Labels, LabelsProperties, SeriesProperties
from eu.mihosoft.vmf.portable.redeclaration.model import (
    ItemProperties, RankedProperties, SpecialItem, SpecialItemProperties, VersionProperties,
)

if not __debug__:
    raise RuntimeError("Enable Python assertions for conformance checks")
item, name = SpecialItem(), RankedProperties.name
assert name.declaration_id.endswith(".Ranked.name")
assert SpecialItemProperties.name.declaration_id.endswith(".SpecialItem.name")
assert SpecialItemProperties.rank.declaration_id == ItemProperties.rank.declaration_id
assert name.bind(item) is item.vmf_type.property("name")
observed: list[object] = []
stop = name.subscribe_recursive(item, lambda change: observed.append(change.new_value))
item.name = "Revised"
stop()
name.set(item, "Later")
assert observed == ["Revised"]
section, tool = Section(), Tool()
section.items.add(tool)
off = section.vmf_changes.add_listener(lambda change: observed.append(name.select(change)))
section.name = tool.name = "Unrelated"
off()
assert observed == ["Revised", None, None]

labels = Labels()
latest = SeriesProperties[str]().latest
latest.set(labels, "A")
assert LabelsProperties.latest.get(labels) == "A"
if TYPE_CHECKING:
    # mypy --warn-unused-ignores checks that each invalid use is rejected.
    latest.get(Counters())  # type: ignore[arg-type]
    latest.set(labels, 42)  # type: ignore[arg-type]
    VersionProperties.major.set  # type: ignore[attr-defined]
