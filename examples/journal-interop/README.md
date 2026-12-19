# VMF journal exchange

One model runs in four languages. Java and C# take turns recording and replaying a change journal. Python reads the resulting JSON snapshot and computes the peak level. The browser uses the generated TypeScript model to render the same gauges and check their IDs and readings.

## Presenting the prepared demo

Download the [prepared demo ZIP](https://github.com/miho/VMF/releases/download/journal-demo-v0.5.0-preview.3/vmf-journal-demo-0.5.0-preview.3.zip) and extract it first. Use a current browser, Java 17 or newer, the .NET 10 runtime and Python 3.10 or newer. The prepared demo runs locally without Gradle, Node.js or network access.

- **Windows** — Double-click `Start Demo.cmd`.
- **macOS or Linux** — In the extracted directory, run `python3 -B server.py`.
- If a browser cannot open automatically, copy the local address from the terminal. Stop the server with Ctrl+C.

### A one-minute walkthrough

1. **Show the shared model.** Choose **Shared model**. The panel begins with one gauge at 0.75 mm. A stable ID identifies each gauge across runtimes.
2. **Send a frame.** Set the two sliders to 3.45 and 4.15 mm. Click **Record & replay**. Java attaches a new gauge and edits the original. A separate .NET process reads the journal and replays both operations against a fresh checkpoint. Python reports a peak of 4.15 mm.
3. **Change direction.** Select **C# → Java**. Select **Model names**, then **Wire names**. Watch both operations switch from `levelMm` to `reading`. The snapshot still uses `level_mm`. The creation type stays `gauge-record`. The **Bindings** tab shows both calls.
4. **Try a conflict.** The receiver starts at 1.50 mm. The first operation attaches a gauge to the working copy. The second expects 0.75 mm and fails. The original checkpoint still has just one gauge at 1.50 mm. Choose **Record & replay** to recover.

Each request launches real Java and .NET processes. The coordinator forwards the V1 journal bytes unchanged and compares the resulting snapshot with the requested edits. The inspector pretty-prints JSON for readability. Choose **Save original JSON** on either JSON tab to keep the corresponding process output, including its original formatting. Elapsed time includes process startup. The generated Python and TypeScript models consume the snapshot only.

## Building from the VMF repository

Use the repository's JDK 11 compilation toolchain and a JDK 17+ launcher, .NET 10 SDK, Node.js 24 with npm, and Python 3.10+. The initial build downloads dependencies. Run these tasks at the repository root.

```sh
./gradlew :vmf:journalDemoZip
python examples/journal-interop/build/demo/server.py
```

The verified directory is `examples/journal-interop/build/demo`. The ZIP sits beside it. To build without archiving, use `:vmf:verifyJournalDemo`.

The model is in `examples/journal-interop/src/main/vmf/probe/plant/vmfmodel/Panel.java` and is included as `Panel.java` in the ZIP. The Java and C# workers are in `java/Exchange.java` and `csharp/Program.cs` in the source example.

## Testing the NuGet package

```sh
./gradlew :vmf:verifyPackedCSharpRuntime
./gradlew :vmf:verifyPublishedCSharpRuntime '-PvmfPublishedVersion=0.5.0'
./gradlew :vmf:journalDemoZip '-PvmfPublishedVersion=0.5.0'
```

The packed check restores a fresh .NET consumer with a byte-verified local VMF package and dependencies from nuget.org. The published check uses nuget.org alone. Both generate the same model from the current checkout. Both assert the journal type, existing edit, creation key, stable IDs, JSON names, replayed readings and checkpoint preservation in each direction.

The snapshot generator emits [typed properties](../../docs/typed-properties.md) by
default. For the 0.5.0 package check the example defines `VMF_LEGACY_RUNTIME` to omit
descriptor groups, untyped builder inputs and metadata factories. The example
still uses the generated typed builders supported by the older runtime.

With `-PvmfPublishedVersion`, the ZIP uses the exact runtime restored from NuGet. The [preview.3 source](https://github.com/miho/VMF/tree/journal-demo-v0.5.0-preview.3) and `0.5.0-preview.3` package support both modes. The `0.5.0-preview.2` runtime corresponds to generator revision `72a71381` and supports the default journal property keys. Preview.1 predates per-format snapshot metadata and fails this consumer check. See [the release guide](https://github.com/miho/VMF/blob/main/docs/RELEASING.md).
