"""Workshop & Catalog JSON interchange scenarios for Python (mirrors Java, C#, and TypeScript)."""

from __future__ import annotations

import json
from typing import Any, Callable

from vmf_runtime import EditBatch, model_type_of

from eu.mihosoft.vmf.example.workshops.model import (
    Catalog,
    ExternalInventory,
    Instrument,
    ModelSnapshot,
    Shelf,
    Station,
    Thermometer,
    Workshop,
    WorkshopProperties,
    WorkshopSite,
)


def write_snapshots() -> dict[str, str]:
    left = Workshop()
    right = model_type_of(left).new_instance()
    assert isinstance(right, Workshop)
    site = model_type_of(WorkshopSite).new_builder().with_value("workshops", [left, right]).build()
    assert isinstance(site, WorkshopSite)
    shared = _station("shared")
    left.stations.add(_station("left"))
    left.stations.add(shared)
    left.favorites.add(shared)
    incoming = ModelSnapshot.index_references(site)
    refreshes = 0

    def refresh(batch: EditBatch) -> None:
        nonlocal refreshes
        _check(
            not batch.failed and right.stations.count == 2 and right.stations.at(0) is shared
            and left.stations.count == 1 and left.favorites.contains(shared),
            "Completed move preserves the favorite",
        )
        uses = incoming.find_usages(shared)
        _check(
            len(uses) == 1 and uses[0].owner is left and WorkshopProperties.favorites.matches(uses[0]),
            "The original workshop still refers to the station",
        )
        refreshes += 1

    unsubscribe = site.vmf_changes.after_edit(refresh)
    try:
        with site.vmf_changes.edit():
            shared.workshop = right
            right.stations.add(_station("right"))
    finally:
        unsubscribe()
        incoming.close()
    _check(refreshes == 1, "One refresh for both changes")

    thermometer = Thermometer(sku="T-1", unit="C")
    instrument = Instrument(sku="I-1")
    catalog = Catalog(products=[thermometer, instrument], featured=thermometer)

    _rejects(lambda: ModelSnapshot.write(left), "detached favorite")
    _rejects(lambda: ModelSnapshot.write_plain(site, WorkshopSite), "live favorite in plain JSON")
    catalog.featured = None
    _rejects(lambda: ModelSnapshot.write_plain(catalog, Catalog), "subtype needing a discriminator")
    catalog.featured = thermometer

    return {
        "workshops": ModelSnapshot.write(site),
        "catalog": ModelSnapshot.write(catalog),
    }


def verify_snapshots(workshop_json: str, catalog_json: str) -> None:
    site: WorkshopSite = ModelSnapshot.read(workshop_json, WorkshopSite)
    _check(site.workshops.count == 2, "Workshop containment count")
    left = site.workshops.at(0)
    right = site.workshops.at(1)
    shared = right.stations.at(0)
    _check(
        left.stations.count == 1
        and left.stations.at(0).name == "left"
        and right.stations.count == 2
        and shared.name == "shared"
        and right.stations.at(1).name == "right",
        "Workshop containment order",
    )
    _check(
        left.favorites.count == 1 and left.favorites.contains(shared) and shared.workshop is right,
        "Workshop favorite identity and opposite link",
    )
    _check(len(site.validate()) == 0, "Valid restored workshop graph")
    _check(not right.stations.add(shared), "Adding the same object is a no-op")
    right.stations.move(0, 1)
    _check(right.stations.at(1) is shared and shared.workshop is right, "Reordering preserves parent and identity")
    left.stations.add(shared)
    _check(
        left.stations.at(1) is shared
        and shared.workshop is left
        and left.favorites.contains(shared)
        and right.stations.count == 1,
        "Reparenting from the containment end after loading",
    )
    before_delete = ModelSnapshot.find_usages(site, shared)
    _check(
        len(before_delete) == 1 and before_delete[0].owner is left
        and WorkshopProperties.favorites.matches(before_delete[0]),
        "Report the favorite before deletion",
    )
    shared.workshop = None
    _check(
        left.favorites.contains(shared) and len(ModelSnapshot.find_usages(site, shared)) == 1,
        "A detached station is still referenced",
    )
    _rejects(lambda: ModelSnapshot.write(site), "favorite outside this site")
    left.stations.add(shared)
    left.stations.add(_station("third"))
    _check(len(left.validate()) > 0, "Collection multiplicity remains active on loaded models")

    wire = json.loads(catalog_json)
    _check(
        "products" not in wire
        and wire["items"][0].get("@vmf-type") == "thermometer"
        and wire["items"][1].get("@vmf-type") == "instrument",
        "Shared wire field name and subtype aliases",
    )
    shelf: Shelf[Instrument] = ModelSnapshot.read(catalog_json, Catalog)
    featured: Instrument | None = shelf.featured
    _check(
        shelf.products.count == 2
        and isinstance(shelf.products.at(0), Thermometer)
        and isinstance(featured, Thermometer)
        and featured.sku == "T-1"
        and featured.unit == "C"
        and shelf.products.at(1).sku == "I-1"
        and not isinstance(shelf.products.at(1), Thermometer)
        and featured is shelf.products.at(0),
        "Typed generic containment, concrete subtype and featured identity",
    )
    # Runtime type check rejects wrong model type in generic containment.
    _rejects(lambda: shelf.products.add(Workshop()), "wrong model type in Shelf<Instrument>.products")  # type: ignore[arg-type]


def round_trip_inventory(json_text: str) -> str:
    inventory: ExternalInventory = ModelSnapshot.read_plain(json_text, ExternalInventory)
    _check(inventory.warehouse_id == "BER-1" and inventory.items.count == 2, "Plain JSON inventory shape")
    first = inventory.items.at(0)
    second = inventory.items.at(1)
    _check(
        first.sku == "A-42"
        and first.quantity == 0
        and first.active is False
        and second.sku == "B-10"
        and second.quantity == 8
        and second.active is True,
        "Plain JSON restores typed values, including zero and false",
    )
    return ModelSnapshot.write_plain(inventory, ExternalInventory)


def verify_invalid_snapshots(workshop: str, catalog: str) -> None:
    _rejects(lambda: ModelSnapshot.read(workshop.replace('"2"', '"missing"'), WorkshopSite), "dangling reference")
    _rejects(lambda: ModelSnapshot.read(workshop.replace('["2"]', '["2", 2]'), WorkshopSite), "duplicate reference")
    _rejects(
        lambda: ModelSnapshot.read(
            workshop.replace('{"name": "right"}', '{"@vmf-id": "2", "name": "right"}'), WorkshopSite
        ),
        "duplicate identity",
    )
    _rejects(
        lambda: ModelSnapshot.read(
            workshop.replace('"favorites": ["2"]', '"@vmf-id": "wrong", "favorites": ["wrong"]'), WorkshopSite
        ),
        "wrong reference type",
    )
    _rejects(
        lambda: ModelSnapshot.read(catalog.replace('"thermometer"', '"unknown-subtype"'), Catalog),
        "unknown subtype alias",
    )
    _rejects(lambda: ModelSnapshot.read_plain(catalog, Catalog), "VMF metadata in plain JSON")
    _rejects(
        lambda: ModelSnapshot.read(
            workshop.replace('"name": "right"', '"name": "right", "name": "dup"'), WorkshopSite
        ),
        "duplicate JSON field name",
    )

    legacy: Catalog = ModelSnapshot.read(
        catalog.replace('"thermometer"', '"eu.mihosoft.vmf.example.workshops.Thermometer"'), Catalog
    )
    _check(
        isinstance(legacy.featured, Thermometer) and legacy.featured is legacy.products.at(0),
        "Legacy JSON with a qualified Java type name",
    )

    large: WorkshopSite = ModelSnapshot.read(
        workshop.replace('"2"', '"9007199254740993"')
        .replace('"@vmf-id": 2', '"@vmf-id": 9007199254740993')
        .replace('{"name": "right"}', '{"@vmf-id": 9007199254740992, "name": "right"}'),
        WorkshopSite,
    )
    target = large.workshops.at(1).stations.at(0)
    _check(large.workshops.at(0).favorites.contains(target), "Large integer wire IDs retain distinct identities")


def _station(name: str) -> Station:
    return Station(name=name)


def _rejects(operation: Callable[[], Any], problem: str) -> None:
    try:
        operation()
    except Exception as err:
        _check(len(str(err)) > 0, f"Missing diagnostic for {problem}")
        return
    raise AssertionError(f"Accepted invalid data: {problem}")


def _check(condition: Any, problem: str) -> None:
    if not condition:
        raise AssertionError(problem)
