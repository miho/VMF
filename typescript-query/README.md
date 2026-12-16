# VMF Query for TypeScript

Optional snapshot preview of incremental queries and validation for generated VMF models.
Use the same version of `@mihosoft/vmf-runtime` and `@mihosoft/vmf-query`. The two packages
share one runtime instance.

```ts
import { ModelQuery } from "@mihosoft/vmf-query";
import { Gauge, GaugeProperties, ModelSnapshot } from "./probe/plant/model.g.js";

// Given a generated Panel instance named panel.
const high = ModelQuery.from(panel, Gauge, ModelSnapshot.registry)
    .where(GaugeProperties.levelMm, level => level > 80)
    .warnWhen(GaugeProperties.levelMm, level => level > 80, "gauge.high", "Above 80")
    .observe();
try {
    console.log(high.count, high.items, high.issues);
    high.onChanged(delta => console.log(delta.added, delta.removed, high.count));
    panel.vmfChanges.edit(() => { panel.gauges.at(0).levelMm = 90; });
} finally {
    high.close();
}
```

Each predicate depends on one property. Warnings cover every candidate in the containment tree.
Ordinary writes update synchronously. An edit on the root produces at most one net delta.
See the [guide and generated model example](https://github.com/miho/VMF/blob/main/docs/incremental-queries.md).
