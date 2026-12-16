# Releasing VMF

How VMF is published to Maven Central (releases and snapshots), the Gradle
Plugin Portal, npm (`@mihosoft/vmf-runtime`), NuGet.org
(`Mihosoft.Vmf.Runtime`), and PyPI (`mihosoft-vmf-runtime`). Maven Central and
Gradle Plugin Portal publishing is done by hand with the scripts below; NuGet,
npm, and PyPI runtimes can be published either via GitHub Actions Trusted
Publishing (`.github/workflows/publish-runtimes.yml`, manual
`workflow_dispatch`, no long-lived tokens) or locally via
`scripts/publish-runtimes.sh` / `scripts/publish-runtimes.ps1`.

## Artifacts and versions

| Artifact | Ecosystem | Build |
|---|---|---|
| `eu.mihosoft.vmf:vmf` (code generator) | Maven Central | root build, project `:vmf` (`core/`) |
| `eu.mihosoft.vmf:vmf-runtime` | Maven Central | root build, project `:vmf-runtime` (`runtime/`) |
| `eu.mihosoft.vmf:vmf-gradle-plugin` + marker | Maven Central + Gradle Plugin Portal | root build, project `:gradle-plugin` |
| `eu.mihosoft.vmf:vmf-jackson` | Maven Central | separate build in `jackson/` |
| `eu.mihosoft.vmf:vmf-maven-plugin` | Maven Central | separate Maven build in `maven-plugin/` |
| `Mihosoft.Vmf.Runtime` (`.nupkg` + `.snupkg`) | NuGet.org | `:vmf:packCSharpRuntime` (`csharp-runtime/`) |
| `@mihosoft/vmf-runtime` (`.tgz`) | npm | `:vmf:packTypeScriptRuntime` (`typescript-runtime/`) |
| `mihosoft-vmf-runtime` (`.whl`) | PyPI | `:vmf:packPythonRuntime` (`python-runtime/`) |

The [Protobuf and gRPC preview](protobuf-and-grpc.md) also builds local
`eu.mihosoft.vmf:vmf-protobuf` and `eu.mihosoft.vmf:vmf-grpc` artifacts with
`./gradlew -p protobuf publishToMavenLocal` followed by
`./gradlew -p grpc publishToMavenLocal` after the runtime. Use
`./gradlew :vmf:packCSharpGrpc` for the local `Mihosoft.Vmf.Grpc` package.
Run `./gradlew :vmf:packTypeScriptGrpc :vmf:packPythonGrpc` for the optional
`@mihosoft/vmf-grpc` and `mihosoft-vmf-grpc` adapters and their matching runtimes.
These preview artifacts remain outside the current registry publication scripts.
Keep the adapter versions and runtime pins in `typescript-grpc/package.json` and
`python-grpc/pyproject.toml` aligned with each runtime when changing versions.
Refresh `typescript-grpc/package-lock.json` after changing the Node package.

`vmfedit` (`vmf-edit` on Central) has its own publishing and is not covered here.

One version for all of them: `publication.version` in
`config/common.properties`, mirrored in `typescript-runtime/package.json`
(`packTypeScriptRuntime` fails if they disagree) and in PEP 440 form in
`python-runtime/pyproject.toml` and `python-runtime/src/vmf_runtime/__init__.py`
(`packPythonRuntime` fails if they disagree). Between releases `main`
carries the next version as `-SNAPSHOT` (PEP 440 `.dev0` for Python).

The Sonatype namespace is `eu.mihosoft`. It belongs to an organization that
also publishes other projects, and the Central Portal enforces **monthly
publishing limits per organization** (about 7 release events, ~1,100 files and
~78 MB per calendar month; the Usage Center at
<https://central.sonatype.com/publishing/usage> is authoritative). Releases
are therefore batched; snapshots are the channel in between.

## Local preview packages

The optional [query](incremental-queries.md), [synchronization](../examples/sync/README.md)
and [MSBuild](../examples/csharp-generation/README.md) packages use the checkout's
snapshot version. Their tests and local packages are separate from registry publication.
From the repository root, use `gradlew.bat` on Windows or `./gradlew` on Linux.

```sh
./gradlew :vmf:verifyIncrementalQueries :vmf:verifySync :vmf:verifyCSharpGeneration
./gradlew :vmf-runtime:publishToMavenLocal :vmf-query:publishToMavenLocal :vmf-sync:publishToMavenLocal
./gradlew :vmf:packCSharpRuntime :vmf:packCSharpGeneration :vmf:packCSharpQuery :vmf:packCSharpSync
```

Java consumers resolve `vmf-query` and `vmf-sync` from Maven local. For a local
NuGet feed, take the matching version of `Mihosoft.Vmf.Runtime` from
`core/build/target-runtimes` and the optional packages from `core/build/query-packages`,
`core/build/sync-packages` and `core/build/generation-tools`. Keep
`Mihosoft.Vmf.Generation` private to the model library. Use a fresh NuGet cache
when testing a rebuilt snapshot under the same version.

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

The script uploads `vmf`, `vmf-runtime`, `vmf-gradle-plugin` (+ marker), then
publishes them to mavenLocal (the `jackson/` build resolves the plugin and
`vmf` from there), uploads `vmf-jackson`, and finally lists what the snapshot
repository serves. To check later which build is live and which commit it was
built from (`Build-Revision` in the jar manifests), no credentials needed:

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
3. Run `./gradlew :vmf:verifyPortableContract :vmf:verifyGrpcPolyglot :vmf:verifyCSharpConformance :vmf:verifyPythonWorkshop :vmf:verifyTypeScriptStockModels :vmf:verifyPythonStockModels checkPerformanceTargets`.
   The Python workshop includes the TypeScript workshop. Check both the per-language results and the
   [cross-language JSON reads](../conformance/portable/README.md#running).
4. `checkPerformanceTargets` verifies correctness locally. For timing, use the
   [local performance comparison](../test-suite/PERFORMANCE.md) with the original baselines and a
   known control in the same environment. Keep the results and failure status. When other work
   affects both builds, shared timing misses alone do not block a release. Investigate repeatable
   slowdowns specific to the candidate. A correctness failure still blocks the release.
5. Test the packaged runtimes with newly generated models, including JSON documents containing
   shared immutable values. Check the staged dependency metadata again after pinning VCollections.

### Publishing a release

1. **Git** (on `main`, after `sh ./build-and-test-all.sh` and multi-target verification are green):
   - set `publication.version=X` in `config/common.properties`, `"version": "X"` in `typescript-runtime/package.json`,
     and the matching PEP 440 version in `python-runtime/pyproject.toml` and `python-runtime/src/vmf_runtime/__init__.py`;
     `git commit config/common.properties typescript-runtime/package.json python-runtime/pyproject.toml python-runtime/src/vmf_runtime/__init__.py -m "release X"`
   - `git tag vX`
   - set the next `Y-SNAPSHOT` (PEP 440 `Y.dev0` in Python) in those files, `git commit config/common.properties typescript-runtime/package.json python-runtime/pyproject.toml python-runtime/src/vmf_runtime/__init__.py -m "development version Y-SNAPSHOT"`
   - `git push origin main && git push origin vX`
2. **Maven Central**, from the tag (`git checkout vX`):

   ```sh
   sh scripts/publish-central.sh            # hand-off for manual review: press "Publish" on the Portal
   sh scripts/publish-central.sh automatic  # hand-off with publishing_type=automatic
   ```

   All four artifacts are uploaded into one staging repository and handed off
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

## TypeScript runtime (npm: `@mihosoft/vmf-runtime`)

### First-time setup & Trusted Publishing (OIDC)
- The npm user account `mihosoft` automatically owns the `@mihosoft` scope — no separate npm organization is required.
- **Bootstrap (first publish only):** npm requires a package to exist before Trusted Publishing can be attached to it. For the very first release (`0.5.0`), publish once locally via `npm login` (or a temporary Granular Access Token stored as `npm.token=...` in `/f/gradle.properties` and `sh scripts/publish-runtimes.sh npm`).
- **Switch to Trusted Publishing (all subsequent releases):** Once `@mihosoft/vmf-runtime` exists on <https://www.npmjs.com>, open its **Settings → Trusted Publisher → GitHub Actions** and link:
  - **Organization / Owner:** `miho`
  - **Repository:** `VMF`
  - **Workflow filename:** `publish-runtimes.yml`
  - **Environment:** *(blank)*
  After that, trigger **Actions → Publish Target Runtimes** on the release tag (`vX`) with `dry_run=false` — npm mints a short-lived OIDC token and attaches a cryptographic `--provenance` badge with no stored secrets.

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
- **Bootstrap first npm prerelease from CLI (once, so the package exists on npm for Trusted Publishing):**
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
sh scripts/publish-runtimes.sh dry-run        # packs both runtimes and runs npm publish --dry-run
sh scripts/publish-runtimes.sh npm            # publishes @mihosoft/vmf-runtime@X as public
# For a SemVer prerelease (e.g. 0.5.0-preview.1):
sh scripts/publish-runtimes.sh npm --version 0.5.0-preview.1 --tag next
```

## C# runtime (NuGet.org: `Mihosoft.Vmf.Runtime`)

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
     - **Glob Patterns and Packages:** `Mihosoft.Vmf.*`
   - Run **Actions → Publish Target Runtimes** in GitHub on the release tag (`vX`) with `target=nuget` (or `all`) and `dry_run=false`. The workflow uses `NuGet/login@v1` with `user: miho` (the NuGet user who created the org policy) to mint a short-lived OIDC key and push `.nupkg` + `.snupkg`.
4. **Alternative — Local CLI push with an API Key:**
   - Open **`miho` → API Keys → Create**, set **Package Owner: `mihosoft`**, scope **Push new packages and package versions**, glob `Mihosoft.Vmf.*`, and save `nuget.apiKey=<key>` in `/f/gradle.properties`.
   - From `git checkout vX`: `sh scripts/publish-runtimes.sh nuget`.

NuGet.org validates and indexes new packages within ~5–15 minutes. Verify at
<https://www.nuget.org/packages/Mihosoft.Vmf.Runtime> (check the rendered
README, Apache-2.0 license, `.NET 10.0` target framework, and symbol package
status).

## Python runtime (PyPI: `mihosoft-vmf-runtime`)

### First-time setup & Trusted Publishing (OIDC)
PyPI supports **Pending Publishers**, so Trusted Publishing works even for the very first publish with no bootstrap API token:

1. Sign in to <https://pypi.org> (with 2FA enabled) and open **Your Account → Publishing → Add a new pending publisher**:
   - **PyPI Project Name:** `mihosoft-vmf-runtime`
   - **Owner:** `miho`
   - **Repository name:** `VMF`
   - **Workflow name:** `publish-runtimes.yml`
   - **Environment name:** *(blank)*
2. Run **Actions → Publish Target Runtimes** in GitHub on a release tag (`vX`) — or on `main` with `prerelease_version=0.5.0-preview.1` — using `target=pypi` (or `all`) and `dry_run=true` first (verifies `build_wheel.py --verify`, `twine check --strict`, and isolated `pip install`), then re-run with `dry_run=false`.
3. `pypa/gh-action-pypi-publish@release/v1` mints a short-lived OIDC token and uploads the pure-Python wheel (`mihosoft_vmf_runtime-<pep440>-py3-none-any.whl`). Once the first upload succeeds, PyPI automatically converts the pending publisher into a project Trusted Publisher.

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

Verify the published package at <https://pypi.org/project/mihosoft-vmf-runtime/> (README, Apache-2.0 license, Python 3.10+ metadata, and `Typing :: Typed` classifier).
