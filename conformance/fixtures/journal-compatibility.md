# Journal compatibility samples

Keep these documents independent of the writers under test. Regenerating them as part of a build would hide drift between versions.

| Files | Origin | Verification |
| --- | --- | --- |
| `journal-0.4.0/uuid-list.*` | Maven Central `vmf-jackson` and `vmf-runtime` 0.4.0, using the release's `VMFJournalCodec.Format` writers and readers | `ExternalValueConformance` checks ordinary rejection, explicit import, current write/read, and replay on a fresh checkpoint. |
| `journal-preview4/java-wire-0.*` | Java 0.5.0-SNAPSHOT consumer paired with C# preview.4, using wire property names | Java `JournalCompositionConformance` and C# `JournalCompositionTests` replay the first Rack segment. |
| `journal-preview4/csharp-model-0.*` | NuGet `Mihosoft.Vmf.Runtime` 0.5.0-preview.4 consumer using model property names | The same two readers replay the first segment with the default binding. |

The 0.4.0 input has one frame. It appends two identical external UUID values to a list whose first entry is null. The 0.4.0 writer selects envelope version 2 because the operation uses the `java.uuid/v1` codec. Each preview.4 input uses envelope version 1. Run `./gradlew :vmf:verifyCSharpConformance` to exercise all three sets in JSON, XML and YAML.
