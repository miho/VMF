# Mihosoft.Vmf.Sync

**Preview** · All Sync APIs and saved session formats can change, including
`SyncMapping`, `SyncSession` and `JournalSession`. Regenerate models and test
your mappings and saved sessions before upgrading.

## Installation

Replace `X.Y.Z` with the version matching your generator. Pin Sync and the
runtime to the same version.

```sh
dotnet add package Mihosoft.Vmf.Runtime --version "[X.Y.Z]"
dotnet add package Mihosoft.Vmf.Sync --version "[X.Y.Z]"
```

Use local mappings to keep independently generated models consistent. For
example, a workflow can share an activity's title with a diagram while each
vertex retains its own position. Choose stable keys, map the shared fields
and reconcile the initial state before opening a session. Call `Flush()`
after an edit, check the result for conflicts and dispose the session when
the editors close.

See the [C# workflow and diagram example](https://github.com/miho/VMF/blob/main/examples/sync/csharp/WorkflowDemo.cs)
and [Sync guide](https://github.com/miho/VMF/blob/main/examples/sync/README.md).
For recording changes to a single model, use [change journals](https://github.com/miho/VMF/blob/main/docs/change-journal.md)
in the runtime. No network service is required.
