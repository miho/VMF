# Bind directly to VMF collections

These two console examples use [Workshop](../csharp-workshop/README.md) with the .NET 10 SDK and the
VMF runtime in this checkout. Generate the shared model once from the repository root.

```sh
./gradlew :vmf:generateCSharpWorkshop
```

Use `gradlew.bat` on Windows. The standard [C# conformance tests](../../conformance/csharp/NativeListBindingTests.cs)
exercise the [binding contract](../../docs/targets/csharp.md#native-collection-binding) without either example dependency.

## WPF collection views on Windows

```powershell
dotnet run --project examples/csharp-binding/Wpf
```

The [smoke test](Wpf/Program.cs) runs on an STA thread without opening a window. It binds
`CollectionViewSource.GetDefaultView` to both `workshop.Stations` and `workshop.AsReadOnly().Stations`.
Adding a second station, moving it to another workshop, removing the first station, undoing and
redoing produce `Add, Remove, Remove, Add, Remove`. A bulk insertion, explicit move and replacement
then produce `Reset, Move, Replace`. Both views must contain the expected object identities.

## Incremental LINQ with NMF Expressions

```sh
dotnet run --project examples/csharp-binding/Linq
```

The [query example](Linq/Program.cs) uses NMF Expressions 2.3.0 only in its own project.

```csharp
var active = workshop.Stations.WithUpdates().Where(s => s.Name == "on");
var activeView = workshop.AsReadOnly().Stations.WithUpdates().Where(s => s.Name == "on");
```

Both subscribed queries receive `Add, Add, Remove, Remove` as one station switches on, a second
active station arrives, the first switches off and the second leaves. This checks live membership
and individual name changes. The example uses immediate .NET events, so each intermediate result
is visible even during a grouped VMF edit. The example verifies that switching a station on
and back off in one edit delivers `Add, Remove` to both queries.

For one net update at the end of an edit, see [incremental queries and validation](../../docs/incremental-queries.md).
The optional VMF query library also tracks warnings and their paths across containment moves.
