# Releasing VMF

The [artifact table](#artifacts-and-versions) lists each package and build.
Maven Central and the Gradle Plugin Portal use manual publication. The NuGet,
npm and PyPI packages can use Trusted Publishing from
[`publish-runtimes.yml`](../.github/workflows/publish-runtimes.yml) or the
local `scripts/publish-runtimes.sh` and `scripts/publish-runtimes.ps1` scripts.

<a id="next-release-scope"></a>
## VMF 0.7.0 release scope

See the [0.7 release notes](0.7.md) for user-visible changes and migration steps.
The feature set is frozen. Verify the final coordinates before publication.
Keep gRPC adapters and the separate query packages out of the release bundle.

- Match generator, plugin and runtime. Regenerate models on all four targets.
  [Migrate Python and TypeScript callers](undo-history.md#migration) to the
  instance methods. Check that the packages expose no module-level edit functions.
- Resolve released VCollections `0.3.8` from Maven Central. Check the runtime POM
  and Gradle metadata for snapshot dependencies, including the sources classifier.
- Verify [grouping and rollback](observing-models.md#edit-and-rollback) U1–U11,
  including structural edits, keyed collections, same-root reciprocal references,
  explicit validation and notification failures after commit. Check delegated
  queries (B6), including lazy initialization and unmarked overrides. Check
  maintenance (U11) on repeated list positions and single-child replacements,
  including transfers, local listener writes, rollback and replay on all four
  targets and on a generated parser with spelling metadata.
- Run the [candidate checks](#verifying-a-release-candidate), including both native
  builds and all 16 JSON and Protobuf journal pairs. Replay archived recordings.
  Check VMF-Text, the simulation kernel and the tutorials using the candidate
  packages. Exercise Flow, Sync and Replay including structural undo.
- Verify the [published tutorials](https://github.com/miho/VMF-Tutorials) and
  VMF-Text against the released packages. Check the version used by each
  public editor against the [README](../README.md).
- Run the manual [VMF CI workflow](../.github/workflows/gradle.yml) for
  C++ exchange and packaged queries. The Linux JDK 17 job also tests Jackson
  2.22.1. Repeat `test verifyPackagedJackson verifyJacksonCompatibility` in
  `targets/java/jackson` with `-PvmfJacksonTestVersion=2.22.1` on JDK 21 and 24.
- For a local rehearsal with final coordinates, isolate both the checkout and
  package caches. Check the install commands inside the NuGet packages, npm
  tarballs and wheel descriptions against the versions they ship. Confirm
  that Sync resolves the matching runtime. Use temporary signing keys only
  for rehearsal and keep those artifacts separate from any release upload.
- The history, journal and Sync previews keep their documented scope. A journal
  segment requires its base model, sequence and checkpoint ID. The stable
  Protobuf v1 snapshot contract remains independent of the journal preview.

## VMF 0.6.0 release scope

VMF 0.6.0 adds locked Protobuf schemas, C++ data interchange, reflective construction
and delegation. The generator and runtime versions must match. Regenerate models
on upgrade. VCollections 0.3.7 remains the runtime dependency.

**The entire Sync API is in preview on all four targets.** The package version
matches the runtime. Local mapping, journal sessions and persisted state may change
in later releases. Pin the exact versions and exercise migrations before upgrading.

| Area | Commitment for 0.6.0 | Evidence before promotion |
|---|---|---|
| [Jackson 2](../targets/java/jackson/README.md) | Model snapshots in JSON, YAML and XML, plus Draft-07 schemas for model JSON | Exercise both selectors and the default factory, published 0.5.0 binaries, optional XML, cross-language documents and Native Image |
| [Protobuf v1](protobuf-and-grpc.md#v1-compatibility) | Self-contained model snapshots within P1–P9 | Recheck frozen bytes, wire locks, malformed input, schema evolution, C++ exchange and both native builds on the candidate |
| [Journal profiles](../conformance/portable/CONTRACT.md#portable-journal-profile) | Keep both profiles in preview, including typed Protobuf journals | Replay the 0.5.0 recording, check both revisions and all writer/reader pairs |
| [Optional modeling modules](../conformance/portable/CONTRACT.md#modules) | Keep typed properties, edit completion, reference lookup, queries and Sync in preview | Run their shared scenarios and verify the selected packages separately |

Keep gRPC and the transport examples under `advanced/` independent. Query remains
a local preview. Run [VMF CI](../.github/workflows/gradle.yml) on the candidate,
check the actual revision and results, then recheck packages with final coordinates.

## Artifacts and versions

| Artifact | Ecosystem | Build |
|---|---|---|
| `eu.mihosoft.vmf:vmf` (code generator) | Maven Central | root build, project `:vmf` (`core/`) |
| `eu.mihosoft.vmf:vmf-runtime` | Maven Central | root build, project `:vmf-runtime` (`targets/java/runtime/`) |
| `eu.mihosoft.vmf:vmf-gradle-plugin` + marker | Maven Central + Gradle Plugin Portal | root build, project `:gradle-plugin` |
| `eu.mihosoft.vmf:vmf-jackson` | Maven Central | separate build in `targets/java/jackson/` |
| `eu.mihosoft.vmf:vmf-protobuf` | Maven Central | separate build in `targets/java/protobuf/` |
| `eu.mihosoft.vmf:vmf-maven-plugin` | Maven Central | separate Maven build in `maven-plugin/` |
| `Mihosoft.Vmf.Runtime` (`.nupkg` + `.snupkg`) | NuGet.org | `:vmf:packCSharpRuntime` (`targets/csharp/runtime/`) |
| `@mihosoft/vmf-runtime` (`.tgz`) | npm | `:vmf:packTypeScriptRuntime` (`targets/typescript/runtime/`) |
| `mihosoft-vmf-runtime` (`.whl`) | PyPI | `:vmf:packPythonRuntime` (`targets/python/runtime/`) |
| `Mihosoft.Vmf.Generation` (`.nupkg`) | NuGet.org, optional MSBuild tool | `:vmf:packCSharpGeneration` (`targets/csharp/generation/`) |
| `eu.mihosoft.vmf:vmf-sync` | Maven Central, include in the combined bundle | root build, project `:vmf-sync` (`targets/java/sync/`) |
| `Mihosoft.Vmf.Sync` (`.nupkg` + `.snupkg`) | NuGet.org, separate Sync selection | `:vmf:packCSharpSync` (`targets/csharp/sync/`) |
| `@mihosoft/vmf-sync` (`.tgz`) | npm, separate Sync selection | `:vmf:packTypeScriptSync` (`targets/typescript/sync/`) |
| `mihosoft-vmf-sync` (`.whl`) | PyPI, separate Sync selection | `:vmf:packPythonSync` (`targets/python/sync/`) |

The [Protobuf v1 contract](protobuf-and-grpc.md#v1-compatibility) covers self-contained model snapshots. The local runtime publishing scripts and
`package_set=runtimes` stage the C#, TypeScript and Python runtimes.
The [gRPC adapters](../advanced/README.md) stay in local builds outside the
Central and runtime publication workflows.
[Sync](#sync-packages) stays in preview and requires a separate selection.
`target=all` selects all registries for that package set. Snapshot uploads to
NuGet, npm and PyPI are blocked. A local dry run works with the checkout's snapshot.

`vmfedit` (`vmf-edit` on Central) has its own publishing and is not covered here.

Use `publication.version` in `config/common.properties` for all packages.
Mirror it in the runtime and optional module manifests in `targets/typescript/*/package.json`
and in PEP 440 form in `targets/python/*/pyproject.toml` and
`targets/python/runtime/src/vmf_runtime/__init__.py`. Pack tasks check declared
versions and matching runtime dependencies. Between releases `main`
carries the next version as `-SNAPSHOT` (PEP 440 `.dev0` for Python).

The `eu.mihosoft` organization shares [Maven Central publishing limits](https://central.sonatype.org/publish/maven-central-publishing-limits/)
across projects. Check the current calendar month's remaining release events, file count
and bytes in the [Usage Center](https://central.sonatype.com/publishing/usage).
Use the organization's actual allowances. Sonatype's public percentile table is
illustrative. [Rehearse the combined bundle](#budget-one-central-upload) before
choosing how many versions to publish.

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
requires `:vmf:verifyCSharpAot` for both package sets.
Install the [native toolchains](../conformance/aot/README.md) for the corresponding rehearsal.

The Central rehearsal writes to each module's `build/artifacts` and uses
`build/central-dry-run/maven` for dependencies between builds. The standalone
builds share the same Maven Central destination and signing configuration.
Inspect the POM, main, sources and Javadoc jars and the manifest's `Build-Revision`.
With signing configured, also inspect the detached signatures.

Run `python scripts/verify_plugin_signing.py` with GnuPG 2.2+ on PATH to
check Gradle plugin signing without publishing credentials. It uses a
temporary key and file repositories to verify the plugin jars, POM and
marker POM when Maven local and staging run together. It also checks
that a local-only invocation and a rehearsal without a key stay unsigned.

The runtime rehearsal runs `:vmf:verifyJournalExchange`. It checks the exact
contents of the runtime feed, runs the NuGet consumer, installs the npm tarball
and Python wheel in isolation and exchanges recorded edits with Java and C#.
Check the npm dry run and wheel metadata. If Twine is installed, the wheel must
pass `twine check --strict`. The manual workflow also checks it for PyPI.

Pack tasks write to `core/build/target-runtimes`. Only the requested version
is copied to `core/build/staged-runtimes/{nuget,npm,pypi}` for verification
and publication. A registry selection applies to its runtime alone.
With `dry_run=true` the manual workflow saves the staged files for inspection.

## MSBuild package

On a release tag, select `package_set=runtimes`, `target=all` or `nuget` and
`include_generation=true`. The workflow tests the generation targets with a
fresh model library and a .NET-only application, then stages the matching
`Mihosoft.Vmf.Generation` package for NuGet. The option uses the checkout
version and cannot be combined with a version override. Keep the tool private
to model library authors with `PrivateAssets="all"`.

## Sync packages

Run `./gradlew :vmf:verifyPackedSync :vmf:verifySync` locally. The first task
stages only the matching Sync NuGet package, symbols, npm tarball and Python
wheel in `core/build/staged-sync/{nuget,npm,pypi}`. It installs them into
fresh consumers using runtimes from `core/build/target-runtimes`. The second
task exercises the shared mapping scenarios across all four languages.
For local Java development, use `:vmf-sync:publishToMavenLocal`.
Java Sync is an explicit `--include-sync` option for the combined Maven bundle.
The default Central scripts still exclude it from remote publication.

For a manual rehearsal select `package_set=sync`, leave `dry_run=true` and
leave the version override blank. The build job has read-only permissions.
Only a separate upload job can request OIDC tokens. A Sync
upload requires an immutable version and its matching runtime on every
selected registry. To check a version independently, run
`python scripts/check_package_registries.py --version X --require-runtime all`
with the intended version in place of `X`. Missing or inconclusive results
stop the upload. For a first npm publication, use the verified tarball with an
authenticated maintainer account and select `target=nuget-pypi` for the other
two registries. The local runtime publishing scripts only upload runtime packages.

The Sync upload job uses the [`vmf-sync` GitHub environment](https://github.com/miho/VMF/settings/environments)
with the `main` branch and `v*` tags. All three registries use the workflow
filename `publish-runtimes.yml` in `miho/VMF`.

| Registry | Sync publisher configuration |
|---|---|
| NuGet | The `mihosoft` policy `vmf-github-release` allows new packages and versions under `Mihosoft.Vmf.*`, including `Mihosoft.Vmf.Sync`. |
| PyPI | Register `mihosoft-vmf-sync` with environment `vmf-sync`. Use a separate configuration for each pending project. |
| npm | Configure `@mihosoft/vmf-sync` individually with environment `vmf-sync` at the first approved upload. [npm's two-day validation window](https://docs.npmjs.com/trusted-publishers/#trusted-publisher-configuration-expiry) starts when the configuration is created. |

## Build optional packages locally

The optional [query](incremental-queries.md), [synchronization](../examples/sync/README.md)
and [MSBuild](../examples/csharp-generation/README.md) packages use the checkout's
snapshot version. Their tests and local packages are separate from registry publication.
From the repository root, use `gradlew.bat` on Windows or `./gradlew` on Linux.

```sh
./gradlew :vmf:verifyIncrementalQueries :vmf:verifyPackedQueries :vmf:verifySync :vmf:verifyCSharpGeneration
./gradlew :vmf:verifyPackedSync :vmf:verifyJournalExchange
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
| `npm.token` (or env `NPM_TOKEN`) | npm Granular Access Token for `@mihosoft/vmf-runtime` |
| `nuget.apiKey` (or env `NUGET_API_KEY`) | NuGet.org API key for `Mihosoft.Vmf.Runtime` |
| `pypi.token` (or env `PYPI_API_TOKEN`) | PyPI API token (`pypi-...`) for `mihosoft-vmf-runtime` |

## Snapshots

Snapshots go to the Central snapshot repository,
<https://central.sonatype.com/repository/maven-snapshots/> (SNAPSHOTs are
enabled for the namespace in the Portal). They are plain uploads: no
validation, no staging, no hand-off. Every push adds a timestamped build that
consumers pick up as the newest `-SNAPSHOT`, and builds are deleted after 90
days under the [current retention policy](https://central.sonatype.org/publish/publish-portal-snapshots/).
Previous VMF-Text snapshot uploads left the organization's release counters
unchanged. Check current usage before budgeting immutable releases.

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
to Central and Maven local. Next come `vmf-jackson` and `vmf-protobuf`.
The script lists snapshot metadata for all six coordinates.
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
    id 'eu.mihosoft.vmf' version '0.7.1-SNAPSHOT'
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
    implementation 'eu.mihosoft.vmf:vmf-jackson:0.7.1-SNAPSHOT'
    implementation 'eu.mihosoft.vmf:vmf-protobuf:0.7.1-SNAPSHOT'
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
VMF pins the released VCollections version in `targets/java/runtime/build.gradle`. When VMF
requires a new VCollections fix, release VCollections first and update
`vcollectionsVersion` before releasing VMF.

### Verifying a release candidate

Use the [portable contract](../conformance/portable/CONTRACT.md#modules) to decide which results must agree.
One set of model declarations generates all four targets. Compare identity, graph edits, validation,
events and history after a peer loads JSON. Native equality follows each language's documented rules.
The [Java and C# suite](../conformance/README.md) additionally checks XML, YAML and extended journals.
The journal grammar remains a [feature preview](change-journal.md), including in a stable VMF build.

1. Run the clean Java build using `build-and-test-all.bat` or `sh ./build-and-test-all.sh`.
2. Check that the Java and C# exchange covers the proposed VCollections dependency.
   Both map and set observer tests run unconditionally.
3. Run `./gradlew :vmf:verifyPortableContract :vmf:verifyPortableJournals :vmf:verifyCSharpConformance :vmf:verifyPythonWorkshop :vmf:verifyTypeScriptStockModels :vmf:verifyPythonStockModels checkPerformanceTargets`.
   The Python workshop includes the TypeScript workshop. Check both the per-language results and the
   [cross-language JSON reads](../conformance/portable/README.md#running).
4. `checkPerformanceTargets` verifies correctness locally. For timing, use the
   [local performance comparison](../test-suite/PERFORMANCE.md) with the original baselines and a
   known control in the same environment. Keep the results and failure status. When other work
   affects both builds, shared timing misses alone do not block a release. Investigate repeatable
   slowdowns specific to the candidate. A correctness failure still blocks the release.
5. For Protobuf, run [native qualification](protobuf-and-grpc.md#verify-the-contract)
   with `./gradlew :vmf:verifyProtobufNative`. Check the two model revisions in both directions
   and the C++ snapshot exchange with Java, .NET, TypeScript and Python.
6. Require [GraalVM Native Image and .NET NativeAOT compatibility](../conformance/aot/README.md).
   Run `./gradlew :vmf:verifyAot` on the candidate. A native build failure, missing registration,
   AOT or trimming warning, or failed native run blocks the release.
   With `jsonschema==4.26.0` installed, run
   `python conformance/schema/verify.py conformance/build/interchange/schema --native core/build/aot/exchange`
   to validate both native snapshots alongside the Java and C# schema fixtures.
7. Run the [Jackson compatibility checks](../targets/java/jackson/README.md#compatibility-with-vmf-050)
   with the baseline and forward Jackson 2 versions on JDK 17, 21 and 24. Check the
   isolated consumers with and without the XML dependency.
8. Test the packaged runtimes with newly generated models, including JSON documents containing
   shared immutable values. Check the staged dependency metadata again after pinning VCollections.

### Budget one Central upload

The [Central Portal accepts a Maven-layout archive](https://central.sonatype.org/publish/publish-portal-upload/).
Combine the six Gradle-built coordinates and the Maven plugin in one archive to
plan for a single [release event](https://central.sonatype.org/publish/publish-portal-usage-center/).
The existing Gradle upload and separate Maven plugin upload use two events.
Choose one route per version.

First run the [Central dry run](#rehearse-publication-locally). Then build the
Maven plugin against the same local repository. These commands work on a
snapshot and need no signing key.

```sh
(cd maven-plugin && sh ./maven.sh -B -ntp -nsu "-Dmaven.repo.local=$PWD/../build/central-dry-run/maven" -Prelease clean package)
python scripts/central_bundle.py
python scripts/central_bundle.py --releases 2
```

```powershell
$local = (Resolve-Path .\build\central-dry-run\maven).Path
Push-Location maven-plugin
try { .\maven.bat -B -ntp -nsu "-Dmaven.repo.local=$local" -Prelease clean package } finally { Pop-Location }
python scripts/central_bundle.py
```

The [planner](../scripts/central_bundle.py) reads the current build of each
coordinate, checks the POM versions and Gradle JAR hashes, and includes the
flattened plugin POM. It requires the same `Build-Revision` on every primary
Gradle JAR, including Sync when selected. The marker is POM-only. Source and
Javadoc JARs are covered by the Gradle metadata hashes. Rebuild from a clean
tag for release since a Git revision cannot distinguish uncommitted changes.

The planner budgets four checksum files and a 2 KiB allowance for one detached
signature per payload. It reports uncompressed bytes. Two releases
use the same measured sizes for comparison. Add `--include-sync` only when the
Java Sync preview is part of the plan. Query, MSBuild and gRPC packages stay out.

- Pass `--remaining EVENTS FILES MB` with the **remaining** organization capacity
  in that order, using decimal MB. The command exits unsuccessfully if any estimate
  exceeds the supplied amount. Without these numbers the planner reports unknown capacity.
- Use `--prepare build/central-rehearsal` to write an unsigned tree with checksums.
  Choose a new directory each time. Snapshot filenames are normalized for local consumers.
  Never upload this rehearsal. Run `python scripts/test_central_bundle.py` for offline tests.

For an approved release, rebuild from the clean release tag with the final version,
rerun the checks and prepare a fresh tree. Confirm that the dependency versions
and JAR revisions match the intended build. Sign each JAR, POM and Gradle module
file with the release key. Keep the detached `.asc` beside the original. Verify the
[signatures and checksums](https://central.sonatype.org/publish/requirements/),
count the actual files and bytes and recheck the Usage Center. Zip the contents
with `eu/` at the archive root and review them in one Portal deployment.
Verify the published artifacts and both Maven plugin goals with a fresh repository.

### Publishing a release

1. **Git** (on `main`, after `sh ./build-and-test-all.sh` and multi-target verification are green):
   - Set `publication.version=X` in `config/common.properties` and the matching
     package version in `targets/typescript/runtime/package.json`.
   - Set the corresponding PEP 440 version in `targets/python/runtime/pyproject.toml`
     and `targets/python/runtime/src/vmf_runtime/__init__.py`. Match optional
     modules and their runtime requirements when building them. Run the local rehearsals.
   - Commit all those files together and tag the release commit with `git tag vX`.
   - Update the same files to the next `Y-SNAPSHOT` (`Y.dev0` for Python),
     refresh affected lock files and commit the development version.
   - `git push origin main && git push origin vX`
2. **Maven Central**, from the tag (`git checkout vX`). Prefer the
   [combined upload](#budget-one-central-upload). If the Maven plugin is being
   [handled separately](#maven-plugin-release), use the Gradle-only route below.

   ```sh
   sh scripts/publish-central.sh            # hand-off for manual review: press "Publish" on the Portal
   sh scripts/publish-central.sh automatic  # hand-off with publishing_type=automatic
   ```

   The five libraries and the plugin marker are uploaded into one staging repository and handed off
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

Skip this separate upload if the plugin is included in the combined archive.
The Gradle-only `scripts/publish-central.sh` script does not include the Maven plugin.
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
separately for `@mihosoft/vmf-runtime` and `@mihosoft/vmf-sync`.
Start each new configuration when its first successful trusted publish can
follow within two days. In **Settings → Trusted Publisher**, select GitHub Actions.

- **Organization / Owner:** `miho`
- **Repository:** `VMF`
- **Workflow filename:** `publish-runtimes.yml`
- **Environment:** *(blank)* for runtime, `vmf-sync` for [Sync](#sync-packages)

Before tagging, sign in as a maintainer and check both packages with the
[npm CLI](https://docs.npmjs.com/cli/commands/npm-trust/). Confirm that each
entry matches the workflow and environment above and allows direct publication.

```sh
npm trust list @mihosoft/vmf-runtime
npm trust list @mihosoft/vmf-sync
```

A successful runtime upload only verifies the runtime publisher. If Sync
returns HTTP 404 on `PUT`, check its own entry before retrying. For a missing
publisher, preview the corresponding command below. Remove `--dry-run` only
for that package when ready to register it and publish.

```sh
npm trust github @mihosoft/vmf-runtime --repo miho/VMF --file publish-runtimes.yml --allow-publish --dry-run
npm trust github @mihosoft/vmf-sync --repo miho/VMF --file publish-runtimes.yml --env vmf-sync --allow-publish --dry-run
```

In **Publish Target Runtimes**, `target=npm` selects npm alone. The default
`package_set=runtimes` covers the runtime. Select `package_set=sync`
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
- For a local runtime upload, use a fresh, approved prerelease version.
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
sh scripts/publish-runtimes.sh dry-run        # checks all three runtime packages
sh scripts/publish-runtimes.sh npm            # publishes @mihosoft/vmf-runtime
# For a SemVer prerelease (e.g. 0.5.0-preview.1):
sh scripts/publish-runtimes.sh npm --version 0.5.0-preview.1 --tag next
```

## C# runtime on NuGet.org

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
./gradlew :vmf:verifyPublishedCSharpRuntime '-PvmfPublishedVersion=0.7.0'
```

Use the [0.7.0 generator](https://github.com/miho/VMF/tree/v0.7.0) with the 0.7.0 runtimes.
The optional 0.7.0 Sync packages use the same version. Their entire API remains in preview.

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
     - **Glob Patterns and Packages** should cover `Mihosoft.Vmf.Runtime`.
       Check the [Sync policy](#sync-packages) separately. Verify coverage in the organization's
       [trusted publishing policy](https://learn.microsoft.com/en-us/nuget/nuget-org/trusted-publishing)
       before uploading. The workflow sends each package with its
       [adjacent symbol package](https://learn.microsoft.com/en-us/nuget/create-packages/symbol-packages-snupkg).
   - Run **Actions → Publish Target Runtimes** in GitHub on the release tag (`vX`) with `target=nuget` (or `all`) and `dry_run=false`. The workflow uses `NuGet/login@v1` with `user: miho` (the NuGet user who created the org policy) to mint a short-lived OIDC key and push `.nupkg` + `.snupkg`.
4. **Alternative — Local CLI push with an API Key:**
   - Open **`miho` → API Keys → Create**, set **Package Owner: `mihosoft`**, scope **Push new packages and package versions**, glob `Mihosoft.Vmf.*`, and save `nuget.apiKey=<key>` in `/f/gradle.properties`.
   - From `git checkout vX`: `sh scripts/publish-runtimes.sh nuget`.

NuGet.org validates and indexes new packages within ~5–15 minutes. Verify at
<https://www.nuget.org/packages/Mihosoft.Vmf.Runtime> (check the rendered
README, Apache-2.0 license, `.NET 10.0` target framework, and symbol package
status).

## Python runtime on PyPI

### First-time setup & Trusted Publishing (OIDC)
Verify each project's Trusted Publisher separately. Use a
[Pending Publisher](https://docs.pypi.org/trusted-publishers/creating-a-project-through-oidc/)
for a new project before its first approved publication. A pending publisher
leaves the name unreserved until that upload succeeds.

1. Sign in to <https://pypi.org> (with 2FA enabled) and open **Your Account → Publishing → Add a new pending publisher**:
   - Use `mihosoft-vmf-runtime` for the runtime.
   - **Owner:** `miho`
   - **Repository name:** `VMF`
   - **Workflow name:** `publish-runtimes.yml`
   - **Environment name:** *(blank)* for runtime. Use `vmf-sync` for the separate [Sync](#sync-packages) publisher.
2. Select the package set in **Actions → Publish Target Runtimes** with `target=pypi` and `dry_run=true` to verify wheel records, isolated installation and `twine check --strict`.
3. For an approved immutable version, the upload job downloads the selected artifact from the same run. `pypa/gh-action-pypi-publish@release/v1` publishes its checked wheels using OIDC. Once the first upload succeeds, PyPI converts the pending publisher into a project Trusted Publisher.

### SemVer-to-PEP-440 version mapping
`targets/python/runtime/build_wheel.py` and `core/gradle/python-toolchain.gradle` convert VMF versions to canonical PEP 440 automatically:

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

Check the [runtime](https://pypi.org/project/mihosoft-vmf-runtime/) metadata, README and version requirements after publication.
