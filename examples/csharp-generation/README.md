# Compile Workshop as a .NET model library

The [model library](Workshop.Model/Workshop.Model.csproj) owns the build step.
The [Java declarations](../csharp-workshop/src/main/vmf) stay in their own project.
The [application](Consumer/Program.cs) can use either a project reference during
development or the compiled model package from a local NuGet feed.

## Verify the whole workflow

From the VMF repository root, use the .NET 10 SDK, the Java toolchains for this
checkout and Python 3.10 or later. Use `gradlew.bat` on Windows.

```sh
./gradlew :vmf:verifyCSharpGeneration
```

This task installs the current Java generator and runtime in Maven local and
packs two local NuGet packages. It runs the [build checks](check_build.py) on
a temporary copy of the declarations. It checks clean and incremental builds,
source addition, edits, renaming, exclusion and deletion, stale output recovery, failed generation,
version mismatch, design-time evaluation, rebuild and concurrent Debug and
Release configurations. It also checks the compiled model package for leaked
source, generator dependencies or build targets.

For the application test, the script creates a fresh NuGet cache and restricts
the feed to the model library, runtime and its dependencies. The process has
the .NET SDK on its path and no Java or Gradle tools. The application reads
a Java snapshot, checks the favorite by identity, and uses the generated
`Workshop.Properties.Favorites` descriptor to identify its read-only
[incoming reference](../../docs/reference-usages.md). It then moves the station
out and back and checks native notifications on the read-only list. Java
then reads `build/workshops.json` and checks identity and the inverse link.

## Build and pack the library yourself

For VMF 0.7.0, use NuGet.org for `Mihosoft.Vmf.Generation` and `Mihosoft.Vmf.Runtime`.
With the JDK, .NET SDK and Gradle wrapper installed, run
`dotnet build examples/csharp-generation/Workshop.Model -c Release`.
The generator comes from Maven Central. Use `PrivateAssets="all"` for Generation.

For a **local development build**, prepare the tooling from the checkout instead.
These PowerShell commands run at the repository root.

```powershell
.\gradlew.bat :publishToMavenLocal :vmf-runtime:publishToMavenLocal :vmf:packCSharpGeneration :vmf:packCSharpRuntime
$example = "examples/csharp-generation"
$feed = "$example/build/feed"
$env:NUGET_PACKAGES = Join-Path $PWD "$example/build/author-packages"
dotnet build "$example/Workshop.Model" -c Release --source core/build/generation-tools --source core/build/target-runtimes --source https://api.nuget.org/v3/index.json
dotnet pack "$example/Workshop.Model" -c Release --no-restore -o $feed
```

During development, pass `-p:UseProject=true` to the consumer's restore and build
commands and use the same three sources as the library. It will use the
`ProjectReference` and regenerate the library as needed. See the [build package
guide](../../targets/csharp/generation/README.md) for wrapper paths and snapshot refreshes.

## Run the application from the compiled package

Only the .NET SDK and access to the package sources are needed here. An
application team can put the library and runtime packages in one feed.
This example keeps them separate to demonstrate what the application needs.

```powershell
$env:NUGET_PACKAGES = Join-Path $PWD "$example/build/consumer-packages"
dotnet build "$example/Consumer" -c Release --source $feed --source core/build/target-runtimes --source https://api.nuget.org/v3/index.json
dotnet run --project "$example/Consumer" -c Release --no-build -- examples/csharp-workshop/fixtures/workshops.json "$example/build/returned.json"
```
