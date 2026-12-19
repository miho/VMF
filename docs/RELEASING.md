# Releasing VMF

The [artifact table](#artifacts-and-versions) lists each package and build.
Maven Central and the Gradle Plugin Portal use manual publication. The NuGet,
npm and PyPI packages can use Trusted Publishing from
[`publish-runtimes.yml`](../.github/workflows/publish-runtimes.yml) or the
local `scripts/publish-runtimes.sh` and `scripts/publish-runtimes.ps1` scripts.

## Artifacts and versions

| Artifact | Ecosystem | Build |
|---|---|---|
| `eu.mihosoft.vmf:vmf` (code generator) | Maven Central | root build, project `:vmf` (`core/`) |
| `eu.mihosoft.vmf:vmf-runtime` | Maven Central | root build, project `:vmf-runtime` (`runtime/`) |
| `eu.mihosoft.vmf:vmf-gradle-plugin` + marker | Maven Central + Gradle Plugin Portal | root build, project `:gradle-plugin` |
| `eu.mihosoft.vmf:vmf-jackson` | Maven Central | separate build in `jackson/` |
| `eu.mihosoft.vmf:vmf-protobuf` | Maven Central | separate build in `protobuf/` |
| `eu.mihosoft.vmf:vmf-grpc` | Maven Central | separate build in `grpc/` |
| `eu.mihosoft.vmf:vmf-maven-plugin` | Maven Central | separate Maven build in `maven-plugin/` |
| `Mihosoft.Vmf.Runtime` (`.nupkg` + `.snupkg`) | NuGet.org | `:vmf:packCSharpRuntime` (`csharp-runtime/`) |
| `@mihosoft/vmf-runtime` (`.tgz`) | npm | `:vmf:packTypeScriptRuntime` (`typescript-runtime/`) |
| `mihosoft-vmf-runtime` (`.whl`) | PyPI | `:vmf:packPythonRuntime` (`python-runtime/`) |
| `Mihosoft.Vmf.Grpc` (`.nupkg` + `.snupkg`) | NuGet.org | `:vmf:packCSharpGrpc` (`csharp-grpc/`) |
| `@mihosoft/vmf-grpc` (`.tgz`) | npm | `:vmf:packTypeScriptGrpc` (`typescript-grpc/`) |
| `mihosoft-vmf-grpc` (`.whl`) | PyPI | `:vmf:packPythonGrpc` (`python-grpc/`) |
| `Mihosoft.Vmf.Sync` (`.nupkg` + `.snupkg`) | NuGet.org, separate Sync selection | `:vmf:packCSharpSync` (`csharp-sync/`) |
| `@mihosoft/vmf-sync` (`.tgz`) | npm, separate Sync selection | `:vmf:packTypeScriptSync` (`typescript-sync/`) |
| `mihosoft-vmf-sync` (`.whl`) | PyPI, separate Sync selection | `:vmf:packPythonSync` (`python-sync/`) |

The [Protobuf and gRPC v1 contract](protobuf-and-grpc.md#v1-compatibility) is frozen for testing.
The current builds remain snapshots. The local publishing scripts and the default
`package_set=runtimes` workflow selection pair each runtime with its gRPC adapter.
[Sync](#sync-packages) stays in preview and requires a separate selection.
`target=all` selects all registries for that package set. Snapshot uploads to
NuGet, npm and PyPI are blocked. A local dry run works with the checkout's snapshot.

`vmfedit` (`vmf-edit` on Central) has its own publishing and is not covered here.

Use `publication.version` in `config/common.properties` for all packages.
Mirror it in the runtime, adapter and Sync manifests in `typescript-*/package.json`
and in PEP 440 form in `python-*/pyproject.toml` and
`python-runtime/src/vmf_runtime/__init__.py`. The pack tasks check the
declared versions and adapter dependencies. Between releases `main`
carries the next version as `-SNAPSHOT` (PEP 440 `.dev0` for Python).

The Sonatype namespace is `eu.mihosoft`. It belongs to an organization that
also publishes other projects, and the Central Portal enforces **monthly
publishing limits per organization** (about 7 release events, ~1,100 files and
~78 MB per calendar month; the Usage Center at
<https://central.sonatype.com/publishing/usage> is authoritative). Releases
are therefore batched; snapshots are the channel in between.

## Check public package listings

Run `python scripts/check_package_registries.py` from the checkout to look up
the version in `config/common.properties`. Use `--version 0.5.0` to compare with
the published runtimes. This read-only check needs no publisher credentials.
For snapshots it queries [Central's snapshot repository](https://central.sonatype.org/publish/publish-portal-snapshots/)
for that version and checks public NuGet, npm and PyPI metadata for the matching
local package versions. The Python version ends in `.dev0`.

The report distinguishes a listed version, a package with other versions and
a missing public listing (HTTP 404). An inconclusive lookup such as a timeout,
access error or malformed response reports `unknown` and exits nonzero. A 404
on Central's snapshot endpoint applies only to the requested snapshot.
Check name ownership and trusted publisher settings separately in each
registry before the first approved upload. Public metadata cannot confirm
either of them. Run `python scripts/test_check_package_registries.py` to test
the report offline.

## Rehearse publication locally

Run from the checkout with JDK 11 and 17, .NET 10, Node 24, npm and Python 3.12
with pip. These commands do not require registry credentials or upload packages.

```sh
sh scripts/publish-central.sh dry-run
sh scripts/publish-runtimes.sh dry-run
```

```powershell
.\scripts\publish-central.ps1 -DryRun
.\scripts\publish-runtimes.ps1 -Mode dry-run
```

The Central scripts require `:vmf:verifyJavaAot` before staging. A NuGet upload
requires `:vmf:verifyCSharpAot` for both package sets and `:vmf:verifyGrpcAot`
when the gRPC adapter is included.
Install the [native toolchains](../conformance/aot/README.md) for the corresponding rehearsal.

The Central rehearsal writes to each module's `build/artifacts` and uses
`build/central-dry-run/maven` for dependencies between builds. The standalone
builds share the same Maven Central destination and signing configuration.
The rehearsal ends with a Java loopback call using the staged Maven artifacts.
After staging, rerun it with `./gradlew -p examples/grpc-polyglot/maven verifyMavenGrpc`.
The [consumer](../examples/grpc-polyglot/maven/build.gradle) resolves VMF from
the local POMs and jars only, ignoring Gradle module metadata and Maven local.
A missing transitive codec or runtime dependency fails the build.
Inspect the POM, main, sources and Javadoc jars and the manifest's `Build-Revision`.
With signing configured, also inspect the detached signatures.

Run `python scripts/verify_plugin_signing.py` with GnuPG 2.2+ on PATH to
check Gradle plugin signing without publishing credentials. It uses a
temporary key and file repositories to verify the plugin jars, POM and
marker POM when Maven local and staging run together. It also checks
that a local-only invocation and a rehearsal without a key stay unsigned.

The runtime rehearsal runs `:vmf:verifyPackedGrpc` and `:vmf:verifyPackedCSharpRuntime`.
The [Workshop test](../examples/grpc-polyglot/README.md) stages its own Maven
artifacts, creates a wire lock from declarations, builds clients using the
NuGet, npm and Python packages and exchanges snapshots with both hosts.
It can run independently of the Central rehearsal.
Check the two npm dry runs and the wheel metadata.
If Twine is installed, both wheels must pass `twine check --strict`. The manual
workflow also checks them with Twine for the PyPI target.

Pack tasks write to `core/build/target-runtimes`. Only the requested version
is copied to `core/build/staged-runtimes/{nuget,npm,pypi}` for verification
and publication. A registry selection applies to the runtime and adapter pair.
With `dry_run=true` the manual workflow saves the staged files for inspection.

## Sync packages

Run `./gradlew :vmf:verifyPackedSync :vmf:verifySync` locally. The first task
stages only the matching Sync NuGet package, symbols, npm tarball and Python
wheel in `core/build/staged-sync/{nuget,npm,pypi}`. It installs them into
fresh consumers using runtimes from `core/build/target-runtimes`. The second
task exercises the shared mapping scenarios across all four languages.
Java Sync remains a Maven local package.

For a manual rehearsal select `package_set=sync`, leave `dry_run=true` and
leave the version override blank. The build job has read-only permissions.
Only a separate upload job can request OIDC tokens. An approved future Sync
upload requires an immutable version and its matching runtime on every
selected registry. To check a version independently, run
`python scripts/check_package_registries.py --version X --require-runtime all`
with the intended version in place of `X`. Missing or inconclusive results
stop the upload. The local runtime publishing scripts stay scoped to the
runtime and gRPC pair.

The Sync upload job uses the [`vmf-sync` GitHub environment](https://github.com/miho/VMF/settings/environments)
with the `main` branch and `v*` tags. All three registries use the workflow
filename `publish-runtimes.yml` in `miho/VMF`.

| Registry | Sync publisher configuration |
|---|---|
| NuGet | The `mihosoft` policy `vmf-github-release` allows new packages and versions under `Mihosoft.Vmf.*`, including `Mihosoft.Vmf.Sync`. |
| PyPI | Register `mihosoft-vmf-sync` with environment `vmf-sync`. Keep the gRPC environment blank. PyPI requires distinct configurations for two pending project names. |
| npm | Configure `@mihosoft/vmf-sync` individually with environment `vmf-sync` at the first approved upload. [npm's two-day validation window](https://docs.npmjs.com/trusted-publishers/#trusted-publisher-configuration-expiry) starts when the configuration is created. |

## Local preview packages

The optional [query](incremental-queries.md), [synchronization](../examples/sync/README.md)
and [MSBuild](../examples/csharp-generation/README.md) packages use the checkout's
snapshot version. Their tests and local packages are separate from registry publication.
From the repository root, use `gradlew.bat` on Windows or `./gradlew` on Linux.

```sh
./gradlew :vmf:verifyIncrementalQueries :vmf:verifyPackedQueries :vmf:verifySync :vmf:verifyCSharpGeneration
./gradlew :vmf:verifyPackedSync :vmf:verifySyncGrpc
./gradlew :vmf-runtime:publishToMavenLocal :vmf-query:publishToMavenLocal :vmf-sync:publishToMavenLocal
./gradlew :vmf:packCSharpRuntime :vmf:packCSharpGeneration :vmf:packCSharpQuery :vmf:packCSharpSync
```

Java consumers resolve `vmf-query` and `vmf-sync` from Maven local. For a local
NuGet feed, take the matching version of `Mihosoft.Vmf.Runtime` from
`core/build/target-runtimes` and the optional packages from `core/build/query-packages`,
`core/build/sync-packages` and `core/build/generation-tools`. Keep
`Mihosoft.Vmf.Generation` private to the model library. Use a fresh NuGet cache
when testing a rebuilt snapshot under the same version.

`:vmf:verifyPackedQueries` builds and tests the local npm package and Python wheel in
`core/build/query-packages` against their matching runtimes. They stay outside the publication feed.

## Credentials

The scripts read a Gradle properties file and pass its entries as `-P`
arguments. Nothing is copied into `~/.gradle`. The default is
`/f/gradle.properties` (`F:\gradle.properties`, an encrypted drive: mount it
first); set `VMF_PUBLISH_PROPS` to use another file.

| Property | Used for |
|---|---|
| `mavenCentralUsername`, `mavenCentralPassword` | Central Portal user token (uploads, staging API, Portal API) |
| `signing.keyId`, `signing.password`, `signing.secretKeyRingFile` | GPG signatures (required for releases; snapshots are signed too if present) |
| `gradle.publish.key`, `gradle.publish.secret` | Gradle Plugin Portal |
| `npm.token` (or env `NPM_TOKEN`) | npm Granular Access Token for `@mihosoft/vmf-runtime` and `@mihosoft/vmf-grpc` |
| `nuget.apiKey` (or env `NUGET_API_KEY`) | NuGet.org API key for `Mihosoft.Vmf.Runtime` and `Mihosoft.Vmf.Grpc` |
| `pypi.token` (or env `PYPI_API_TOKEN`) | PyPI API token (`pypi-...`) for `mihosoft-vmf-runtime` and `mihosoft-vmf-grpc` |

## Snapshots

Snapshots go to the Central snapshot repository,
<https://central.sonatype.com/repository/maven-snapshots/> (SNAPSHOTs are
enabled for the namespace in the Portal). They are plain uploads: no
validation, no staging, no hand-off. Every push adds a timestamped build that
consumers pick up as the newest `-SNAPSHOT`, and builds are deleted after 90
days. Snapshot uploads **do not count toward the monthly limits** (verified
with VMF-Text on 2026-10-20: two snapshot pushes left the organization's
numbers in the Usage Center unchanged; snapshots are listed under a separate
`eu.mihosoft.snapshots` row).

Publish a snapshot from a clean `main` whose `build-and-test-all` is green:

```powershell
# Windows (PowerShell):
.\scripts\publish-central.ps1
```

```sh
# Linux / macOS:
sh scripts/publish-central.sh
```

The root build publishes `vmf`, `vmf-runtime`, `vmf-gradle-plugin` and its marker
to Central and Maven local. Next come `vmf-jackson`, `vmf-protobuf` and
`vmf-grpc`. The codec is also installed locally so the gRPC build resolves
the same version. The script lists snapshot metadata for all seven coordinates.
To check the live builds and `Build-Revision` values later, run the read-only helper.

```sh
sh scripts/central-staging.sh snapshots
```

Publish snapshots from `main` only, so that the snapshot repository always
shows a merged state; try branches with `publishToMavenLocal`.

### Using a snapshot

`settings.gradle`:

```groovy
pluginManagement {
    repositories {
        maven {
            url = uri('https://central.sonatype.com/repository/maven-snapshots/')
            mavenContent { snapshotsOnly() }
        }
        gradlePluginPortal()
        mavenCentral()
    }
}
```

`build.gradle`:

```groovy
plugins {
    id 'eu.mihosoft.vmf' version '0.5.1-SNAPSHOT'
}

repositories {
    mavenCentral()
    maven {
        url = uri('https://central.sonatype.com/repository/maven-snapshots/')
        mavenContent { snapshotsOnly() }
    }
}

dependencies {
    // only if needed
    implementation 'eu.mihosoft.vmf:vmf-jackson:0.5.1-SNAPSHOT'
    // vmf-grpc already depends on vmf-protobuf
    implementation 'eu.mihosoft.vmf:vmf-protobuf:0.5.1-SNAPSHOT'
    implementation 'eu.mihosoft.vmf:vmf-grpc:0.5.1-SNAPSHOT'
}
```

A snapshot version of the VMF plugin adds the snapshot repository for `vmf`
and `vmf-runtime` by itself (since #89); the project repository above is
needed for other snapshot dependencies such as `vmf-jackson`. Gradle caches
snapshots for 24 hours: use `--refresh-dependencies` to get a build that was
published in the meantime. This includes CI runs that restore a Gradle cache.

## Releases

Ask before publishing a release to Central: the monthly limits are shared.

A release must not depend on `-SNAPSHOT` versions: check the dependencies
first (`grep -n -- "-SNAPSHOT['\"]" build.gradle */build.gradle` lists the
literal ones; the VMF version itself comes from `config/common.properties`).
VMF pins the released VCollections version in `runtime/build.gradle`. When VMF
requires a new VCollections fix, release VCollections first and update
`vcollectionsVersion` before releasing VMF.

### Verifying a 0.5 release candidate

Use the [portable contract](../conformance/portable/CONTRACT.md#modules) to decide which results must agree.
One set of model declarations generates all four targets. Compare identity, graph edits, validation,
events and history after a peer loads JSON. Native equality follows each language's documented rules.
The [Java and C# suite](../conformance/README.md) additionally checks XML, YAML and portable journals.
The journal grammar remains a [feature preview](change-journal.md), including in a stable VMF build.

1. Run the clean Java build using `build-and-test-all.bat` or `sh ./build-and-test-all.sh`.
2. Resolve the proposed VCollections artifact and set `VMF_CONFORMANCE_PREPARED_MEMBERSHIP=1` for the
   Java and C# suite. The strict check requires both map and set preparation hooks. The ordinary suite
   alone can pass with earlier snapshots that lack these hooks.
3. Run `./gradlew :vmf:verifyPortableContract :vmf:verifyGrpcPolyglot :vmf:verifyPackedGrpc :vmf:verifyCSharpConformance :vmf:verifyPythonWorkshop :vmf:verifyTypeScriptStockModels :vmf:verifyPythonStockModels checkPerformanceTargets`.
   The Python workshop includes the TypeScript workshop. Check both the per-language results and the
   [cross-language JSON reads](../conformance/portable/README.md#running).
4. `checkPerformanceTargets` verifies correctness locally. For timing, use the
   [local performance comparison](../test-suite/PERFORMANCE.md) with the original baselines and a
   known control in the same environment. Keep the results and failure status. When other work
   affects both builds, shared timing misses alone do not block a release. Investigate repeatable
   slowdowns specific to the candidate. A correctness failure still blocks the release.
5. For Protobuf and gRPC, run [native qualification](protobuf-and-grpc.md#verify-the-contract)
   with `./gradlew :vmf:verifyProtobufNative`. Check the two model revisions in both directions
   and the C++ client with the Java and NativeAOT .NET hosts.
6. Require [GraalVM Native Image and .NET NativeAOT compatibility](../conformance/aot/README.md).
   Run `./gradlew :vmf:verifyAot` on the candidate. A native build failure, missing registration,
   AOT or trimming warning, or failed native run blocks the release.
7. Test the packaged runtimes with newly generated models, including JSON documents containing
   shared immutable values. Check the staged dependency metadata again after pinning VCollections.

### Publishing a release

1. **Git** (on `main`, after `sh ./build-and-test-all.sh` and multi-target verification are green):
   - Set `publication.version=X` in `config/common.properties` and the matching
     package version in both `typescript-runtime/package.json` and `typescript-grpc/package.json`.
     Match the adapter's VMF peer dependency to the runtime. In `typescript-grpc/`,
     refresh `package-lock.json` with `npm install --package-lock-only --ignore-scripts`.
   - Set the corresponding PEP 440 version in `python-runtime/pyproject.toml`,
     `python-runtime/src/vmf_runtime/__init__.py` and `python-grpc/pyproject.toml`,
     including the adapter's runtime requirement. Run the local rehearsals.
   - Commit all those files together and tag the release commit with `git tag vX`.
   - Update the same files to the next `Y-SNAPSHOT` (`Y.dev0` for Python),
     refresh the lock file and commit the development version.
   - `git push origin main && git push origin vX`
2. **Maven Central**, from the tag (`git checkout vX`):

   ```sh
   sh scripts/publish-central.sh            # hand-off for manual review: press "Publish" on the Portal
   sh scripts/publish-central.sh automatic  # hand-off with publishing_type=automatic
   ```

   The six libraries and the plugin marker are uploaded into one staging repository and handed off
   once, so a release is **one** Portal deployment (one release event). The
   script looks up the key of the open staging repository
   (`scripts/central-staging.sh repos open`) and passes it to
   `:vmf:releaseToCentralPortal -PrepositoryKey=<key>`. The hand-off without a
   key (`.../manual/upload/defaultRepository/eu.mihosoft`) failed with HTTP 400
   for this account. `releaseToCentralPortal` skips `-SNAPSHOT` versions.

   Check the result: <https://central.sonatype.com/publishing/deployments>,
   `sh scripts/central-staging.sh status <deploymentId>`, or
   `sh scripts/central-staging.sh published X` (per artifact, Portal API with the
   token; `"published":true` after a minute or two; repo1.maven.org follows
   within about 30 minutes).
3. **Gradle Plugin Portal**, once `vmf` X is published on Central:

   ```sh
   sh ./gradlew :gradle-plugin:publishPlugins --no-daemon $(sh scripts/central-staging.sh props)
   ```

   Group and version come from `gradle-plugin/gradle/publishing.gradle`
   (since #88). 0.2.11 was published with
   `-Pgroup=eu.mihosoft.vmf -Pversion=0.2.11`, before that change.
   `publishPlugins --validate-only` checks without publishing.
4. `git checkout main`.

### Maven plugin release

Build the Maven plugin with the release profile after the matching generator
and runtime are available. This attaches source and Javadoc jars.

```sh
(cd maven-plugin && sh ./maven.sh -B -ntp -Prelease clean install)
(cd test-suite && sh ./maven.sh -B -ntp clean verify)
```

The Maven plugin is published separately from `scripts/publish-central.sh`.
Use the installed POM with resolved versions and the three plugin jars. Sign
each file with the VMF release key and upload the Maven-layout bundle to the
[Central Publisher Portal](https://central.sonatype.org/publish/publish-portal-upload/).
Verify that a clean Maven repository can resolve and run both plugin goals
after publication.

## TypeScript packages on npm

### First-time setup & Trusted Publishing (OIDC)

The `mihosoft` account owns the `@mihosoft` scope. [npm requires an existing
package](https://docs.npmjs.com/cli/v11/commands/npm-trust/#prerequisites) before
you can configure a trusted publisher. Keep new snapshot packages local.
Even [staging a new package](https://docs.npmjs.com/staged-publishing/) with
`npm stage publish` creates a public `0.0.0-stage` placeholder immediately.
Only the staged contents remain private until approval.

For a first approved upload, use the reviewed tarball and an approved immutable
version. Configure [npm Trusted Publishing](https://docs.npmjs.com/trusted-publishers/)
separately for `@mihosoft/vmf-runtime`, `@mihosoft/vmf-grpc` and `@mihosoft/vmf-sync`.
Start each new configuration when its first successful trusted publish can
follow within two days. In **Settings → Trusted Publisher**, select GitHub Actions.

- **Organization / Owner:** `miho`
- **Repository:** `VMF`
- **Workflow filename:** `publish-runtimes.yml`
- **Environment:** *(blank)* for runtime and gRPC, `vmf-sync` for [Sync](#sync-packages)

Preview the two new bindings with the [npm CLI](https://docs.npmjs.com/cli/commands/npm-trust/).
These commands print the configuration locally without starting the two-day
window. They do not check account permissions.

```sh
npm trust github @mihosoft/vmf-grpc --repo miho/VMF --file publish-runtimes.yml --allow-publish --dry-run --json
npm trust github @mihosoft/vmf-sync --repo miho/VMF --file publish-runtimes.yml --env vmf-sync --allow-publish --dry-run --json
```

In **Publish Target Runtimes**, `target=npm` selects npm alone. The default
`package_set=runtimes` covers the runtime and gRPC. Select `package_set=sync`
separately once the matching runtime is available. Both use OIDC and
`--provenance` on an approved upload.

### Prereleases (the NuGet / npm / PyPI equivalent of Maven `-SNAPSHOT`)
NuGet.org, npm, and PyPI versions are immutable — instead of a mutable `-SNAPSHOT`, publish SemVer 2.0 prereleases such as `0.5.0-preview.1`, `0.5.0-preview.2`, etc. (marked **Prerelease** on NuGet, tagged `--tag next` on npm, and converted to PEP 440 `0.5.0a1`, `0.5.0a2` on PyPI, so default installs are unaffected on all three registries):

- **Dry-run locally (no upload):**
  ```powershell
  # Windows (PowerShell):
  .\scripts\publish-runtimes.ps1 -Version 0.5.0-preview.1
  ```
  ```sh
  # Linux / macOS:
  sh scripts/publish-runtimes.sh dry-run --version 0.5.0-preview.1
  ```
- **GitHub Actions (`Publish Target Runtimes`):**
  Run **workflow_dispatch** on `main` with `prerelease_version=0.5.0-preview.1` and `dry_run=true` first (inspect the uploaded artifacts), then re-run with `dry_run=false`.
- If both npm packages need their first upload, use a fresh, approved prerelease version for the pair. If one already exists at that version, upload only the missing tarball.
  ```powershell
  # Windows (PowerShell — uses `npm login` session or npm.token / NPM_TOKEN):
  .\scripts\publish-runtimes.ps1 -Mode npm -Version 0.5.0-preview.1 -NpmTag next
  ```
  ```sh
  # Linux / macOS:
  sh scripts/publish-runtimes.sh npm --version 0.5.0-preview.1 --tag next
  ```

### Local CLI dry-run and publish
From the release tag (`git checkout vX`):

```sh
sh scripts/publish-runtimes.sh dry-run        # tests all six packages and both npm tarballs
sh scripts/publish-runtimes.sh npm            # publishes @mihosoft/vmf-runtime and @mihosoft/vmf-grpc
# For a SemVer prerelease (e.g. 0.5.0-preview.1):
sh scripts/publish-runtimes.sh npm --version 0.5.0-preview.1 --tag next
```

## C# runtime and gRPC adapter on NuGet.org

### Consumer verification

The [journal example](../examples/journal-interop/README.md) builds a fresh .NET 10 consumer with the
generated model and an empty package cache. The release workflow and local publishing script check the actual
NuGet artifact before upload. To reproduce it, use the same version override as the package build, or omit it for the
checkout's snapshot.

```sh
./gradlew :vmf:verifyPackedCSharpRuntime
```

Once NuGet indexes the release, verify the indexed version against the same generator checkout.
Replace the version below with the release being checked. The public check uses nuget.org alone.

```sh
./gradlew :vmf:verifyPublishedCSharpRuntime '-PvmfPublishedVersion=0.5.0'
```

The [0.5.0 generator](https://github.com/miho/VMF/tree/v0.5.0) pairs with the 0.5.0 runtime in each registry.
Generator [`72a71381`](https://github.com/miho/VMF/tree/72a71381) pairs with `0.5.0-preview.2`
for per-format snapshot names, journal type aliases and default property keys. The
[preview.3 generator](https://github.com/miho/VMF/tree/journal-demo-v0.5.0-preview.3) pairs with
`0.5.0-preview.3` for opt-in journal wire property names in both directions.
Generator [`62941ed0`](https://github.com/miho/VMF/tree/62941ed03fd4eb42bd1002a7c9272095e2c4a1a9) pairs with
`0.5.0-preview.4` for [adjacent journal composition](change-journal.md#export-adjacent-segments).
Include the generator revision with each runtime version in release notes.

### First-time registration on NuGet.org
1. **NuGet.org account & organization:** Sign in at <https://www.nuget.org> as `miho` (Microsoft account with 2FA enabled); packages are owned by the `mihosoft` organization.
2. **Reserve the ID prefix (`Mihosoft.*`):**
   - Unlike Maven Central or npm scopes, NuGet package IDs are **first-come, first-served** by default.
   - To protect `Mihosoft.Vmf.Runtime` (and future `Mihosoft.*` packages) and get the verified-prefix checkmark on NuGet.org, email `account@nuget.org` from your registered account email (`info@michaelhoffer.de`) with NuGet owner display name `mihosoft` (the organization), requested prefix `Mihosoft.*`, and brand/project links (`https://github.com/miho/VMF`, Maven `eu.mihosoft`, npm `@mihosoft`). See <https://learn.microsoft.com/en-us/nuget/nuget-org/id-prefix-reservation>.
   - Note: you can already publish `Mihosoft.Vmf.Runtime` before prefix approval, or wait for approval first.
3. **Trusted Publishing (recommended, works even for the first publish):**
   - On NuGet.org (`miho` → **Trusted Publishing → + Create**):
     - **Policy Name:** `vmf-github-release`
     - **Package Owner:** `mihosoft`
     - **CI/CD Provider:** `GitHub Actions`
     - **Repository Owner:** `miho`, **Repository:** `VMF`, **Workflow File:** `publish-runtimes.yml`, **Environment:** *(blank)*
     - **Glob Patterns and Packages** should cover `Mihosoft.Vmf.Runtime`,
       `Mihosoft.Vmf.Grpc` and `Mihosoft.Vmf.Sync`. Verify coverage in the organization's
       [trusted publishing policy](https://learn.microsoft.com/en-us/nuget/nuget-org/trusted-publishing)
       before the first adapter upload. The workflow sends each package with its
       [adjacent symbol package](https://learn.microsoft.com/en-us/nuget/create-packages/symbol-packages-snupkg).
   - Run **Actions → Publish Target Runtimes** in GitHub on the release tag (`vX`) with `target=nuget` (or `all`) and `dry_run=false`. The workflow uses `NuGet/login@v1` with `user: miho` (the NuGet user who created the org policy) to mint a short-lived OIDC key and push `.nupkg` + `.snupkg`.
4. **Alternative — Local CLI push with an API Key:**
   - Open **`miho` → API Keys → Create**, set **Package Owner: `mihosoft`**, scope **Push new packages and package versions**, glob `Mihosoft.Vmf.*`, and save `nuget.apiKey=<key>` in `/f/gradle.properties`.
   - From `git checkout vX`: `sh scripts/publish-runtimes.sh nuget`.

NuGet.org validates and indexes new packages within ~5–15 minutes. Verify at
<https://www.nuget.org/packages/Mihosoft.Vmf.Runtime> (check the rendered
README, Apache-2.0 license, `.NET 10.0` target framework, and symbol package
status).

## Python runtime and gRPC adapter on PyPI

### First-time setup & Trusted Publishing (OIDC)
Verify each project's Trusted Publisher separately. Use a
[Pending Publisher](https://docs.pypi.org/trusted-publishers/creating-a-project-through-oidc/)
for a new project before its first approved publication. A pending publisher
leaves the name unreserved until that upload succeeds.

1. Sign in to <https://pypi.org> (with 2FA enabled) and open **Your Account → Publishing → Add a new pending publisher**:
   - Use `mihosoft-vmf-grpc` for the adapter and `mihosoft-vmf-runtime` for the runtime.
   - **Owner:** `miho`
   - **Repository name:** `VMF`
   - **Workflow name:** `publish-runtimes.yml`
   - **Environment name:** *(blank)* for runtime and gRPC. Use `vmf-sync` for the separate [Sync](#sync-packages) publisher.
2. Select the package set in **Actions → Publish Target Runtimes** with `target=pypi` and `dry_run=true` to verify wheel records, isolated installation and `twine check --strict`.
3. For an approved immutable version, the upload job downloads the selected artifact from the same run. `pypa/gh-action-pypi-publish@release/v1` publishes its checked wheels using OIDC. Once the first upload succeeds, PyPI converts the pending publisher into a project Trusted Publisher.

### SemVer-to-PEP-440 version mapping
`python-runtime/build_wheel.py` and `core/gradle/python-toolchain.gradle` convert VMF versions to canonical PEP 440 automatically:

- `0.5.0` → `0.5.0`
- `0.5.0-preview.1` / `0.5.0-alpha.1` → `0.5.0a1`
- `0.5.0-beta.1` → `0.5.0b1`
- `0.5.0-rc.1` → `0.5.0rc1`
- `0.5.0-SNAPSHOT` → `0.5.0.dev0` (dry-run / local only; refused for PyPI upload)

`pip install mihosoft-vmf-runtime` skips prereleases (`a`/`b`/`rc`) by default unless the user opts in with `--pre` or pins the exact version (e.g. `pip install mihosoft-vmf-runtime==0.5.0a1`).

### Alternative — Local CLI dry-run and publish
Save a PyPI API token as `pypi.token=pypi-...` in `/f/gradle.properties` (or set `PYPI_API_TOKEN`). Both `uv publish` (preferred when installed) and `twine upload` are supported:

```powershell
# Windows (PowerShell):
.\scripts\publish-runtimes.ps1 -Version 0.5.0-preview.1
.\scripts\publish-runtimes.ps1 -Mode pypi -Version 0.5.0-preview.1
```

```sh
# Linux / macOS:
sh scripts/publish-runtimes.sh dry-run --version 0.5.0-preview.1
sh scripts/publish-runtimes.sh pypi --version 0.5.0-preview.1
```

Check both [runtime](https://pypi.org/project/mihosoft-vmf-runtime/) and [adapter](https://pypi.org/project/mihosoft-vmf-grpc/) metadata, READMEs and version requirements after publication.
