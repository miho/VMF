#!/bin/sh
# Packs and publishes the non-Java target runtimes carrying VMF's version:
# - C# (.NET 10): Mihosoft.Vmf.Runtime (.nupkg + .snupkg) -> NuGet.org
# - TypeScript:   @mihosoft/vmf-runtime (.tgz)            -> npmjs.com
# - Python 3.10+: mihosoft-vmf-runtime (.whl)             -> PyPI.org
#
# Run from a clean checkout of the release tag (git checkout vX), or pass
# --version <semver-prerelease> (e.g. 0.5.0-preview.1) to publish a prerelease
# from a -SNAPSHOT branch without mutating tracked files.
# Defaults to dry-run (packs and validates without uploading).
#
#   sh scripts/publish-runtimes.sh dry-run [--version 0.5.0-preview.1]
#   sh scripts/publish-runtimes.sh npm [--version 0.5.0-preview.1] [--tag next]
#   sh scripts/publish-runtimes.sh nuget [--version 0.5.0-preview.1]
#   sh scripts/publish-runtimes.sh pypi [--version 0.5.0-preview.1]
#   sh scripts/publish-runtimes.sh all [--version 0.5.0-preview.1] [--tag next]
#
# Credentials: read from VMF_PUBLISH_PROPS (default /f/gradle.properties) as
# `npm.token`, `nuget.apiKey`, and `pypi.token`, or from environment variables
# NPM_TOKEN, NUGET_API_KEY, and PYPI_API_TOKEN. Tokens are never printed and
# never written to ~/.npmrc or ~/.pypirc.
# See docs/RELEASING.md for first-time registration and Trusted Publishing.
set -e
cd "$(dirname "$0")/.."

MODE="${1:-dry-run}"
[ $# -gt 0 ] && shift
NPM_TAG=""
OVERRIDE_VERSION=""
while [ $# -gt 0 ]; do
  case "$1" in
    --tag)
      shift
      [ $# -gt 0 ] || { echo "--tag requires a value (e.g. next)" >&2; exit 2; }
      NPM_TAG="$1"
      ;;
    --version)
      shift
      [ $# -gt 0 ] || { echo "--version requires a SemVer prerelease (e.g. 0.5.0-preview.1)" >&2; exit 2; }
      OVERRIDE_VERSION="$1"
      ;;
    *)
      echo "unknown argument: $1" >&2
      echo "usage: sh scripts/publish-runtimes.sh [dry-run|npm|nuget|pypi|all] [--version <prerelease>] [--tag <dist-tag>]" >&2
      exit 2
      ;;
  esac
  shift
done

case "$MODE" in
  dry-run|npm|nuget|pypi|all) ;;
  *)
    echo "unknown mode: $MODE (expected dry-run, npm, nuget, pypi, or all)" >&2
    exit 2
    ;;
esac

resolve_python() {
  if [ -n "${VMF_PYTHON:-}" ] && [ -x "$VMF_PYTHON" ]; then
    echo "$VMF_PYTHON"
    return 0
  fi
  for cmd in python3 python3.12 python; do
    if command -v "$cmd" >/dev/null 2>&1; then
      command -v "$cmd"
      return 0
    fi
  done
  echo "could not locate python3 executable (set VMF_PYTHON or add python3 to PATH)" >&2
  exit 2
}

PYTHON_EXE=$(resolve_python)

BASE_VERSION=$(grep -E '^publication.version' config/common.properties | sed -E 's/^[^=]*=\s*//' | tr -d '\r ')
GRADLE_VERSION_ARG=""
if [ -n "$OVERRIDE_VERSION" ]; then
  if ! echo "$OVERRIDE_VERSION" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+-[0-9A-Za-z.-]+$'; then
    echo "--version must be a valid SemVer 2.0 prerelease (e.g. 0.5.0-preview.1), got '$OVERRIDE_VERSION'" >&2
    exit 2
  fi
  case "$OVERRIDE_VERSION" in
    *-SNAPSHOT)
      echo "--version must not end with -SNAPSHOT (use e.g. 0.5.0-preview.1)" >&2
      exit 2
      ;;
  esac
  VERSION="$OVERRIDE_VERSION"
  GRADLE_VERSION_ARG="-PvmfRuntimeVersion=$OVERRIDE_VERSION"
else
  VERSION="$BASE_VERSION"
fi

PEP440_VERSION=$("$PYTHON_EXE" python-runtime/build_wheel.py --pep440 "$VERSION")

REV=$(git rev-parse --short HEAD)
echo "==> target runtimes for VMF $VERSION (pep440=$PEP440_VERSION, commit $REV, mode=$MODE)"
if [ -n "$(git status --porcelain --untracked-files=no)" ]; then
  echo "WARNING: tracked files have uncommitted changes, the packages will not match commit $REV"
fi

if [ "$MODE" != "dry-run" ]; then
  case "$VERSION" in
    *-SNAPSHOT)
      echo "refusing to publish -SNAPSHOT version '$VERSION' to npm/NuGet/PyPI; pass --version 0.5.0-preview.1 or run from a release tag." >&2
      exit 2
      ;;
    *-*)
      [ -n "$NPM_TAG" ] || NPM_TAG="next"
      ;;
  esac
fi

read_prop() {
  key="$1"
  props="${VMF_PUBLISH_PROPS:-/f/gradle.properties}"
  [ -f "$props" ] || return 1
  grep -E "^${key}=" "$props" | head -1 | sed -E 's/^[^=]*=//' | tr -d '\r'
}

OUT_DIR="core/build/target-runtimes"
NUPKG="$OUT_DIR/Mihosoft.Vmf.Runtime.$VERSION.nupkg"
SNUPKG="$OUT_DIR/Mihosoft.Vmf.Runtime.$VERSION.snupkg"
TGZ="$OUT_DIR/mihosoft-vmf-runtime-$VERSION.tgz"
WHL="$OUT_DIR/mihosoft_vmf_runtime-$PEP440_VERSION-py3-none-any.whl"

echo "==> packing C#, TypeScript, and Python runtimes"
NUGET_CHECK=""
case "$MODE" in
  dry-run|nuget|all) NUGET_CHECK=":vmf:verifyPackedCSharpRuntime" ;;
esac
sh ./gradlew --no-daemon :vmf:packCSharpRuntime :vmf:packTypeScriptRuntime :vmf:packPythonRuntime $NUGET_CHECK $GRADLE_VERSION_ARG

[ -f "$NUPKG" ] || { echo "missing NuGet package: $NUPKG" >&2; exit 1; }
[ -f "$TGZ" ] || { echo "missing npm tarball: $TGZ" >&2; exit 1; }
[ -f "$WHL" ] || { echo "missing Python wheel: $WHL" >&2; exit 1; }

if [ "$MODE" = "dry-run" ]; then
  echo "==> NuGet packages ready:"
  ls -lh "$NUPKG"
  [ -f "$SNUPKG" ] && ls -lh "$SNUPKG"
  echo "==> Python wheel ready:"
  ls -lh "$WHL"
  "$PYTHON_EXE" python-runtime/build_wheel.py --verify "$WHL" --version "$VERSION"
  if "$PYTHON_EXE" -m twine --version >/dev/null 2>&1; then
    "$PYTHON_EXE" -m twine check --strict "$WHL"
  fi
  echo "==> npm publish --dry-run:"
  DRY_TAG="$NPM_TAG"
  case "$VERSION" in
    *-*) [ -n "$DRY_TAG" ] || DRY_TAG="next" ;;
  esac
  if [ -n "$DRY_TAG" ]; then
    npm publish "$TGZ" --access public --tag "$DRY_TAG" --dry-run
  else
    npm publish "$TGZ" --access public --dry-run
  fi
  echo "==> dry-run complete (nothing uploaded)."
  exit 0
fi

if [ "$MODE" = "npm" ] || [ "$MODE" = "all" ]; then
  TOKEN="${NPM_TOKEN:-$(read_prop npm.token || true)}"
  [ -n "$TOKEN" ] || { echo "missing npm token: set NPM_TOKEN or add npm.token=... to ${VMF_PUBLISH_PROPS:-/f/gradle.properties}" >&2; exit 2; }
  TMP_NPMRC=$(mktemp)
  trap 'rm -f "$TMP_NPMRC"' EXIT
  chmod 600 "$TMP_NPMRC"
  printf '//registry.npmjs.org/:_authToken=%s\n' "$TOKEN" > "$TMP_NPMRC"
  echo "==> publishing @mihosoft/vmf-runtime@$VERSION to npmjs.org (tag=${NPM_TAG:-latest})"
  if [ -n "$NPM_TAG" ]; then
    NPM_CONFIG_USERCONFIG="$TMP_NPMRC" npm publish "$TGZ" --access public --tag "$NPM_TAG"
  else
    NPM_CONFIG_USERCONFIG="$TMP_NPMRC" npm publish "$TGZ" --access public
  fi
  rm -f "$TMP_NPMRC"
fi

if [ "$MODE" = "nuget" ] || [ "$MODE" = "all" ]; then
  KEY="${NUGET_API_KEY:-$(read_prop nuget.apiKey || true)}"
  [ -n "$KEY" ] || { echo "missing NuGet API key: set NUGET_API_KEY or add nuget.apiKey=... to ${VMF_PUBLISH_PROPS:-/f/gradle.properties}" >&2; exit 2; }
  echo "==> pushing Mihosoft.Vmf.Runtime.$VERSION.nupkg (+ symbols if present) to NuGet.org"
  dotnet nuget push "$NUPKG" --api-key "$KEY" --source https://api.nuget.org/v3/index.json --skip-duplicate
  if [ -f "$SNUPKG" ]; then
    dotnet nuget push "$SNUPKG" --api-key "$KEY" --source https://api.nuget.org/v3/index.json --skip-duplicate
  fi
fi

if [ "$MODE" = "pypi" ] || [ "$MODE" = "all" ]; then
  PYPI_TOKEN="${PYPI_API_TOKEN:-$(read_prop pypi.token || true)}"
  [ -n "$PYPI_TOKEN" ] || { echo "missing PyPI API token: set PYPI_API_TOKEN or add pypi.token=... to ${VMF_PUBLISH_PROPS:-/f/gradle.properties}" >&2; exit 2; }
  "$PYTHON_EXE" python-runtime/build_wheel.py --verify "$WHL" --version "$VERSION"
  echo "==> publishing mihosoft-vmf-runtime==$PEP440_VERSION to PyPI"
  if command -v uv >/dev/null 2>&1; then
    UV_PUBLISH_TOKEN="$PYPI_TOKEN" uv publish --check-url https://pypi.org/simple/ "$WHL"
  elif "$PYTHON_EXE" -m twine --version >/dev/null 2>&1; then
    TWINE_USERNAME="__token__" TWINE_PASSWORD="$PYPI_TOKEN" "$PYTHON_EXE" -m twine upload --non-interactive --skip-existing "$WHL"
  else
    echo "neither 'uv' nor 'twine' is installed; install one or use GitHub Actions Trusted Publishing (.github/workflows/publish-runtimes.yml)" >&2
    exit 2
  fi
fi

echo "==> done."
