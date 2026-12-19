# VMF Query for Python

Optional snapshot preview of incremental queries and validation for generated VMF models.
Install `mihosoft-vmf-query` with its matching `mihosoft-vmf-runtime` wheel.

```python
from vmf_query import ModelQuery
from probe.plant.model import Gauge, GaugeProperties, ModelSnapshot

# Given a generated Panel instance named panel.
high = (
    ModelQuery(panel, Gauge, ModelSnapshot.registry)
    .where(GaugeProperties.level_mm, lambda level: level > 80)
    .warn_when(GaugeProperties.level_mm, lambda level: level > 80, "gauge.high", "Above 80")
)
with high.observe() as live:
    print(live.count, live.items, live.issues)
    live.on_changed(lambda delta: print(delta.added, delta.removed, live.count))
    with panel.vmf_changes.edit():
        panel.gauges.at(0).level_mm = 90
```

Each predicate depends on one property. Warnings cover every candidate in the containment tree.
Ordinary writes update synchronously. An edit on the root produces at most one net delta.
See the [guide and generated model example](https://github.com/miho/VMF/blob/main/docs/incremental-queries.md).
