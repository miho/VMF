# Mihosoft.Vmf.Sync

**API status: Preview.** This applies to the entire Sync API, including
`SyncMapping`, `SyncSession` and `JournalSession`. The 0.6.0 package version
matches the VMF runtime. Sync APIs and saved session formats may change
in later releases. Pin matching versions, regenerate models and test your
mappings and saved sessions before upgrading.

## Use Sync in a .NET 10 model application

```sh
dotnet add package Mihosoft.Vmf.Runtime --version 0.6.0
dotnet add package Mihosoft.Vmf.Sync --version 0.6.0
```

Use local mappings to keep independently generated models consistent. For
example, a workflow can share an activity's title with a diagram while each
vertex retains its own position. Choose stable keys, map the shared fields
and reconcile the initial state before opening a session. Call `Flush()`
after an edit, check the result for conflicts and dispose the session when
the editors close.

See the [C# workflow and diagram example](https://github.com/miho/VMF/blob/v0.6.0/examples/sync/csharp/WorkflowDemo.cs)
and [Sync guide](https://github.com/miho/VMF/blob/v0.6.0/examples/sync/README.md).
For recording changes to a single model, use [change journals](https://github.com/miho/VMF/blob/v0.6.0/docs/change-journal.md)
in the runtime. No network service is required.
