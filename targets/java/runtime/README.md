# VMF Java runtime

Generated Java models use `eu.mihosoft.vmf:vmf-runtime`. Match the runtime to
the [generator and build plugin](../../../gradle-plugin/README.md), then
regenerate the models when upgrading. The [Java guide](../../../docs/targets/java.md)
covers the generated API and [0.7 migration](../../../docs/0.7.md).

## Editing in 0.7

`root.vmf().edit(action)` keeps writes when the action throws.
On a supported tree, `root.vmf().atomicEdit(action)` restores the previous
state silently. A listener failure after commit leaves the change in place.
To require a valid result, call `root.vmf().content().requireValid()` at the
end of the atomic body and catch failures outside it.

Register a local rule with `root.vmf().changes().maintain("name", rule)`.
See [maintaining dependent values](../../../docs/observing-models.md#maintain-dependent-properties)
for registration lifetime, query delegates, history and replay.
