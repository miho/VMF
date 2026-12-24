# Generate a VMF model library during dotnet build

`Mihosoft.Vmf.Generation` is an optional, private build dependency for authors of
.NET 10 model libraries. The application uses the compiled model and its VMF runtime.
See the [Workshop example](https://github.com/miho/VMF/tree/main/examples/csharp-generation)
for the model project and a consumer.

## Set up the model library

Use the .NET 10 SDK and a full JDK compatible with the project's Gradle wrapper
(tested with JDK 21 and Gradle 9). The model project stays separate. This first
integration accepts Java declarations from **one** `.vmfmodel` package under
`src/main/vmf`, with VMF and its runtime on the generator classpath. Restore
`Mihosoft.Vmf.Generation` and `Mihosoft.Vmf.Runtime` from NuGet.org. The
Gradle wrapper resolves the matching generator and runtime from Maven Central.

In the project file, replace `X.Y.Z` with the package's version. This pins both NuGet packages and the generator to the same build.

```xml
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup>
    <TargetFramework>net10.0</TargetFramework>
    <ImplicitUsings>enable</ImplicitUsings>
    <Nullable>enable</Nullable>
    <VmfModelProject>../Model</VmfModelProject>
    <VmfGeneratorVersion>X.Y.Z</VmfGeneratorVersion>
  </PropertyGroup>
  <ItemGroup>
    <PackageReference Include="Mihosoft.Vmf.Generation" Version="[$(VmfGeneratorVersion)]" PrivateAssets="all" />
    <PackageReference Include="Mihosoft.Vmf.Runtime" Version="[$(VmfGeneratorVersion)]" />
  </ItemGroup>
</Project>
```

The tooling uses the model project's wrapper by default. To use a shared wrapper,
set `VmfGradleWrapper` relative to the C# project, for example `../../gradlew`.
On Windows the target adds `.bat` to an extensionless path. Use `VmfModelExclude`
for absolute MSBuild exclusion patterns when a project contains several packages.
Keep the generation package private so the library exposes only the runtime dependency.

## Generation and incremental builds

Run `dotnet build`, then `dotnet pack`. MSBuild checks the resolved NuGet runtime
version and runs the existing Java VMF CLI via a small Gradle project in
`obj/<configuration>/<framework>/vmf`. It reads declarations from the model project
without running that project's build. A matching VMF version in Maven local takes
precedence over Maven Central and the Central snapshot repository. When MSBuild
reruns generation, Gradle rechecks remote snapshots if there is no local copy.
The CLI receives one argument per source file, so very large models can reach
the operating system's command line length limit. Custom generator classpaths
and Java build plugins are outside this first workflow.

The target hashes source paths and contents, wrapper and tooling files, the version
and options. A changed input triggers generation from scratch. A matching successful
build with its generated source present skips Gradle. For a repacked snapshot under
the same version, refresh the NuGet cache and change `VmfGeneratorRevision` to a new
build identifier, or run `dotnet build -t:Rebuild`. Use a separate intermediate
directory for each configuration, as the .NET SDK does by default.

IDE design-time builds include the most recent generated source if available.
Run a regular build after first checkout or after editing the declarations.
On failure, check the Java compiler diagnostic, wrapper path and `JAVA_HOME`.
The next regular build retries generation. No Gradle task runs at project evaluation.
