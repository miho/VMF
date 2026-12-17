#!/bin/sh
# Publishes the version in config/common.properties to Maven Central:
# vmf, vmf-runtime and vmf-gradle-plugin (+ plugin marker) from the root build,
# vmf-jackson, vmf-protobuf and vmf-grpc.
#
# - a -SNAPSHOT version goes to the Central snapshot repository: plain uploads,
#   no staging, no hand-off, and it does not count toward the Portal's monthly
#   publishing limits
# - a release version is uploaded to the staging API and handed off as ONE Portal
#   deployment (counts as one release event)
#
# Run from a clean checkout of the commit to publish, after
# `sh ./build-and-test-all.sh` is green on it.
#
#   sh scripts/publish-central.sh dry-run    # local repositories only, no credentials required
#   sh scripts/publish-central.sh            # release: manual review, press Publish on the Portal
#   sh scripts/publish-central.sh automatic  # release: hand-off with publishing_type=automatic
#
# Credentials: VMF_PUBLISH_PROPS (default /f/gradle.properties), see
# docs/RELEASING.md. The Gradle Plugin Portal step (publishPlugins) is separate.
set -eu
cd "$(dirname "$0")/.."
VERSION=$(grep -E '^publication.version' config/common.properties | sed -E 's/^[^=]*=\s*//' | tr -d '\r ')
MODE="${1:-user_managed}"
case "$MODE" in
  dry-run) TASK=publishAllPublicationsToBuildDirRepository ;;
  user_managed|automatic) TASK=publishAllPublicationsToMavenCentralRepository
    PROPS=$(sh scripts/central-staging.sh props) ;;
  *) echo "usage: sh scripts/publish-central.sh [dry-run|user_managed|automatic]" >&2; exit 2 ;;
esac
REV=$(git rev-parse --short HEAD)
echo "==> VMF $VERSION (commit $REV, $TASK)"
if [ -n "$(git status --porcelain --untracked-files=no)" ]; then
  echo "WARNING: tracked files have uncommitted changes, the artifacts will not match commit $REV"
fi

# Finish the native checks before any publication task can upload an artifact.
sh ./gradlew --no-daemon :vmf:verifyJavaAot

# Resolve Jackson's plugin, the codec's runtime and the adapter's codec from this build.
publish_module() {
  if [ "${MODE}" = dry-run ]; then
    sh ./gradlew --no-daemon "-Dmaven.repo.local=$PWD/build/central-dry-run/maven" "$@" "$TASK"
  else
    sh ./gradlew --no-daemon "$@" "$TASK" $PROPS
  fi
}
publish_module publishToMavenLocal
publish_module -p jackson
publish_module -p protobuf publishToMavenLocal
publish_module -p grpc
if [ "$MODE" = dry-run ]; then
  sh ./gradlew --no-daemon -p examples/grpc-polyglot/maven verifyMavenGrpc
  echo "==> local Maven artifacts ready in each project's build/artifacts (nothing uploaded)."
  exit 0
fi

case "$VERSION" in
  *-SNAPSHOT)
    echo "==> SNAPSHOT: no staging hand-off needed; on https://central.sonatype.com/repository/maven-snapshots/ within a minute:"
    sh scripts/central-staging.sh snapshots "$VERSION"
    exit 0 ;;
esac

echo "==> staging repositories (open)"
sh scripts/central-staging.sh repos open
KEY=$(sh scripts/central-staging.sh repos open | awk 'NR==1 && $1 != "(no" {print $1}')
[ -n "$KEY" ] || { echo "no open staging repository found" >&2; exit 1; }
echo "==> hand-off of $KEY (publishing_type=$MODE)"
sh ./gradlew :vmf:releaseToCentralPortal -PsonatypeNamespace=eu.mihosoft -PrepositoryKey="$KEY" -PpublishingType="$MODE" --no-daemon $(sh scripts/central-staging.sh props | grep mavenCentral)
echo "==> released repositories"
sh scripts/central-staging.sh repos released
DEP=$(sh scripts/central-staging.sh repos released | awk '$3 != "None" {print $3}' | head -1)
[ -n "$DEP" ] && { echo "==> deployment $DEP"; sh scripts/central-staging.sh status "$DEP"; }
echo "==> done. Check https://central.sonatype.com/publishing/deployments and the Usage Center."
