# Finding incoming references

The [Workshop model](../examples/csharp-workshop/src/main/vmf/eu/mihosoft/vmf/example/workshops/vmfmodel/Workshop.java)
allows one workshop to favorite a station in another workshop. Before deleting the station, an editor
can show the properties that still refer to it. Java, C#, TypeScript and Python implement the
[`reference-usages` preview](../conformance/portable/CONTRACT.md#incoming-references-extended-preview).

## Check once

In Java, import `eu.mihosoft.vmf.runtime.core.VMFReferences`.

```java
for (var use : VMFReferences.findUsages(site, station)) {
    var property = use.getProperty();
    String slot = use.getPosition().isPresent() ? "[" + use.getPosition().getAsInt() + "]" : "";
    System.out.println(property.getName() + slot + " on " + use.getOwner());
}
```

In C#, use the model's generated reflection registry.

```csharp
foreach (var use in ModelSnapshot.Reflection.FindUsages(site, station))
{
    var slot = use.Position is int index ? $"[{index}]" : "";
    Console.WriteLine($"{use.Property.Name}{slot} on {use.Owner}");
}
```

In TypeScript and Python, the generated `ModelSnapshot` supplies the model registry. An editor
can list affected properties before deleting a station.

```typescript
for (const use of ModelSnapshot.findUsages(site, station)) {
    const slot = use.position === undefined ? "" : `[${use.position}]`;
    console.log(use.property.name + slot, use.owner);
}
```

```python
for use in ModelSnapshot.find_usages(site, station):
    slot = "" if use.position is None else f"[{use.position}]"
    print(use.property.name + slot, use.owner)
```

For the example above the owner is the workshop with the favorite, and the property is `favorites`.
The scan visits the root and each distinct contained owner once in depth-first order. It reads
non-owning model references in VMF property order, including both ends of a reciprocal reference.
It skips containment, inverse containers and opaque scalar values. A list can contribute multiple
positions for one target. Lists and ordered sets count from zero, including any null slots.
Single references and unordered sets have no position.

A target and its read-only view match by identity. A distinct object with equal content does
not match. Supply `site.asReadOnly()` (Java and TypeScript), `site.AsReadOnly()` (C#) or
`site.as_read_only()` (Python) to get projected owners. In TypeScript and Python the property
is reflection metadata. Its name is the logical VMF name. Python also exposes the generated
attribute as `use.property.member_name`. The result captures the occurrences and positions at
lookup time. Owners remain live, so look up positions again before editing.

To select one kind of reference, pass each result to a [typed descriptor](typed-properties.md).
Use `Workshop.Properties.favorites.matches(use)` in Java, `Workshop.Properties.Favorites.Matches(use)`
in C# or `WorkshopProperties.favorites.matches(use)` in TypeScript and Python.
This checks the owner type as well as the logical property name. The same test works on
index results and read-only views. The result keeps the projection chosen by the root.

## Keep an index open for repeated lookups

```java
try (var index = VMFReferences.index(site)) {
    station.setWorkshop(right);
    var afterMove = index.findUsages(station);
    station.setWorkshop(null);
    var afterDetach = index.findUsages(station);
}
```

```csharp
using var index = ModelSnapshot.Reflection.IndexReferences(site);
station.Workshop = right;
var afterMove = index.FindUsages(station);
station.Workshop = null;
var afterDetach = index.FindUsages(station);
```

```typescript
const index = ModelSnapshot.indexReferences(site);
try {
    station.workshop = right;
    const afterMove = index.findUsages(station);
    station.workshop = null;
    const afterDetach = index.findUsages(station);
} finally {
    index.close();
}
```

```python
with ModelSnapshot.index_references(site) as index:
    station.workshop = right
    after_move = index.find_usages(station)
    station.workshop = None
    after_detach = index.find_usages(station)
```

The favorite survives both the move and the detach. A detached target is still discoverable.
A detached **owner** stops contributing usages, even if a reference from inside the site points to it.

Use the index on one writer and query it after the mutation returns or inside
[`afterEdit`](observing-models.md#explicit-edit-completion) (`after_edit` in Python). Immediate callbacks
may run before invalidation or while a reparent is in progress. Consult the final state after a
failed edit too. Inside an [atomic edit](observing-models.md#edit-and-rollback), lookups scan the
tentative graph without caching it because rollback sends no events.
Closing releases the subscription, root and cached objects.
Results still held by the caller continue to reference their owners.

## Check document membership before saving

The ordinary containment and validation rules allow references outside the document. For a
self-contained document in Java or C#, add a [validation rule](model-validation.md) to check that each favorite
belongs to a workshop in this site. These rules expect a mutable `WorkshopSite` root.

```java
var validator = ModelValidator.builder().withRule(Workshop.class, (shop, context) -> {
    var site = (WorkshopSite) context.getRoot();
    var favorites = Workshop.Properties.favorites;
    for (var favorite : favorites.get(shop)) {
        var parent = favorite.getWorkshop();
        if (parent == null || site.getWorkshops().stream().noneMatch(w -> w == parent)) {
            context.report(ValidationIssue.Severity.ERROR, "external.favorite", favorites.name(),
                    "Favorite station is outside this site");
        }
    }
}).build();
var report = validator.validate(document);
```

```csharp
var validator = ModelValidator.NewBuilder(ModelSnapshot.Reflection).WithRule<Workshop>((shop, context) =>
{
    var site = (WorkshopSite)context.Root;
    var favorites = Workshop.Properties.Favorites;
    foreach (var favorite in favorites.Get(shop))
    {
        if (favorite.Workshop is not { } parent || !site.Workshops.Any(w => ReferenceEquals(w, parent)))
        {
            context.Report(ValidationSeverity.Error, "external.favorite", favorites.Name,
                "Favorite station is outside this site");
        }
    }
}).Build();
var report = validator.Validate(document);
```

If the first workshop favorites a detached station the rule reports `/workshops/0/favorites`.
The editor can ask the user how to resolve the link. Neither lookup nor validation changes the graph.

The [TypeScript](../examples/csharp-workshop/typescript/scenarios.ts) and
[Python](../examples/csharp-workshop/python/scenarios.py) workshop readers check the incoming
favorite before deletion, detach the station and confirm that the snapshot writer rejects the
external reference. The application can run its own membership check before saving. For instance,
check that each favorite's `workshop` is one of the site's workshops by identity.

## Cost and implementation choices

A scan subscribes to nothing. An index builds a table keyed by target identity and subscribes to
recursive changes on the underlying root. A reference edit invalidates only the owner's outgoing
entries. The next lookup reads the final references of each affected owner once. A containment
change drops the table. The next lookup rebuilds it to capture both new membership and traversal
order. Use scans for occasional checks or when every lookup follows a structural change.

### Java and C#

These are illustrative local measurements from a Windows development machine on the 0.5.1
snapshot. The graph contained one `ArchiveNode` root with the indicated number of children.
Each child initially referenced itself through `anchor`. Each edit switched the first child's
anchor between itself and the second child, then looked up the first child. A move swapped the
first two children before lookup. Time columns are microseconds per operation.

| Runtime | Children | Scan | Open, look up, close | Indexed lookup | Edit + scan | Edit + indexed lookup | Move + indexed lookup | Extra live heap |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Java 21 | 32 | 6.19 | 13.1 | 0.025 | 6.85 | 0.18 | 9.33 | 32 KiB |
| Java 21 | 4096 | 874 | 4884 | 0.027 | 797 | 0.77 | 1481 | 3.76 MiB |
| .NET 10 | 32 | 17.9 | 27.0 | 0.149 | 16.2 | 0.76 | 24.0 | 22 KiB |
| .NET 10 | 4096 | 1893 | 4676 | 0.095 | 1744 | 0.61 | 3624 | 2.77 MiB |

Each timing is the median of seven warmed batches in one process. Java used a 256 MiB heap and
Serial GC. .NET used Release mode with tiered compilation disabled. Heap estimates compare forced
collections before and after opening indexes on previously scanned roots totaling 8192 children,
divided by root count. They include observation state. Workloads with many references per owner
or many incoming edges to a single target will differ. These figures are outside the regression gate.

### TypeScript and Python

The [TypeScript](../conformance/portable/typescript/references.ts) and
[Python](../conformance/portable/python/references.py) checks count getter calls on 128 children.
Creating the index reads each child's `reference` once. A rename adds zero reads. Two changes to
the same child's reference add one read at the next lookup.

The following local measurements used the packaged 0.5.1 snapshot on Windows with a generated
`ListModel`. Each child initially referenced itself through `sibling`. An edit switched the first
child's sibling between itself and the second child. A move swapped the first two children.
Every lookup targeted the original first child. Times are microseconds per operation.

| Runtime | Children | Scan | Open, look up, close | Indexed lookup | Edit + scan | Edit + indexed lookup | Move + indexed lookup | Extra live heap |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Node 24.20 | 32 | 5.97 | 15.8 | 0.216 | 5.65 | 0.76 | 15.5 | 23 KiB |
| Node 24.20 | 4096 | 702 | 2021 | 0.220 | 699 | 6.48 | 1983 | 2.73 MiB |
| CPython 3.12.10 | 32 | 48.7 | 95.4 | 0.808 | 49.8 | 4.90 | 96.6 | 32 KiB |
| CPython 3.12.10 | 4096 | 5975 | 13494 | 0.798 | 5979 | 4.92 | 13753 | 3.92 MiB |

Each timing is the median of seven batches after three warmups. Heap estimates use the same
8192-child method as above, with Node's `heapUsed` and Python's `tracemalloc` after garbage
collection. Compare strategies within each runtime. The graph types and memory accounting
differ across the two tables. The timings are illustrative and impose no CI thresholds.
