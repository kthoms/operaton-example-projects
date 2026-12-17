#!/usr/bin/env bash
# Renders the overlays "demo" and "lean" and checks what the deployment depends on: the replicas of the doubled
# platform apps, pinned images, the Routes, resource limits on every container, and the structure of every resource
# (kubeconform; the OpenShift kinds are checked where a schema is published, otherwise skipped). Also checks that the
# base images of the four Dockerfiles built in the cluster are fully qualified: OpenShift's buildah enforces short
# names and refuses "FROM alpine:3.22".
#
# Renders with "oc kustomize" when oc is installed, otherwise with the pinned kustomize image; YAML is turned into
# JSON with the pinned yq image and checked with jq. Needs Docker unless oc is installed (kubeconform and yq always
# run as containers).
#
#   openshift/render-test.sh
set -euo pipefail

example_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

KUSTOMIZE_IMAGE="registry.k8s.io/kustomize/kustomize:v5.7.1"
YQ_IMAGE="docker.io/mikefarah/yq:4.47.2"
KUBECONFORM_IMAGE="ghcr.io/yannh/kubeconform:v0.7.0"

# The images built in the cluster (BuildConfig -> ImageStream with local lookup), referenced by name and tag.
BUILT_IMAGES="engine portal worker-java worker-bash"
BUILT_TAG="dev"

failures=0
fail() {
  echo "FAIL: $*" >&2
  failures=$((failures + 1))
}

render() {
  local overlay="$1"
  if command -v oc >/dev/null 2>&1; then
    oc kustomize "$example_root/openshift/overlays/$overlay"
  else
    # The kustomize image is published for amd64 only (emulated on Apple silicon).
    docker run --rm --platform linux/amd64 -v "$example_root:/example:ro" -w /example "$KUSTOMIZE_IMAGE" \
      build "openshift/overlays/$overlay"
  fi
}

# All rendered resources as one JSON array.
as_json() {
  docker run --rm -i "$YQ_IMAGE" -o=json -I=0 '.' | jq -s 'map(select(. != null))'
}

check_replicas() {
  local overlay="$1" json="$2" expected="$3"
  local name want got
  for pair in $expected; do
    name="${pair%=*}"
    want="${pair#*=}"
    got="$(jq -r --arg n "$name" '[.[] | select((.kind == "Deployment" or .kind == "StatefulSet") and .metadata.name == $n)
      | (.spec.replicas // 1)] | if length == 1 then .[0] else "missing" end' <<<"$json")"
    [[ "$got" == "$want" ]] || fail "$overlay: $name has $got replicas, expected $want"
  done
}

check_images() {
  local overlay="$1" json="$2" image name tag
  while IFS= read -r image; do
    name="${image%%:*}"
    tag="${image##*:}"
    if [[ " $BUILT_IMAGES " == *" $name "* && "$image" == "$name:$BUILT_TAG" ]]; then
      # An in-cluster image: its ImageStream must resolve local names, its BuildConfig must produce exactly this tag.
      jq -e --arg n "$name" 'any(.[]; .kind == "ImageStream" and .metadata.name == $n and .spec.lookupPolicy.local == true)' \
        <<<"$json" >/dev/null || fail "$overlay: $image has no ImageStream $name with lookupPolicy.local"
      jq -e --arg t "$image" 'any(.[]; .kind == "BuildConfig" and .spec.output.to.kind == "ImageStreamTag" and .spec.output.to.name == $t)' \
        <<<"$json" >/dev/null || fail "$overlay: no BuildConfig builds $image"
      continue
    fi
    # Everything else: fully qualified (registry/...), with a tag that is not "latest" or a digest.
    if [[ ! "$image" =~ ^[a-z0-9.-]+\.[a-z]+(:[0-9]+)?/[a-z0-9._/-]+(:[A-Za-z0-9._-]+|@sha256:[0-9a-f]{64})$ ]]; then
      fail "$overlay: image $image is not a fully qualified, tagged reference"
    elif [[ "$tag" == "latest" ]]; then
      fail "$overlay: image $image uses the tag latest"
    fi
  done < <(jq -r '.[] | (.spec.template.spec // empty) | ((.initContainers // []) + .containers)[] | .image' <<<"$json" | sort -u)

  local count
  count="$(jq '[.[] | (.spec.template.spec // empty) | .containers[]] | length' <<<"$json")"
  ((count > 0)) || fail "$overlay: no containers rendered"
}

check_resources() {
  local overlay="$1" json="$2" missing
  missing="$(jq -r '.[] | select(.spec.template.spec) | .metadata.name as $w
    | (.spec.template.spec.initContainers // []) + .spec.template.spec.containers | .[]
    | select((.resources.requests.memory and .resources.limits.memory and .resources.requests.cpu) | not)
    | "\($w)/\(.name)"' <<<"$json")"
  [[ -z "$missing" ]] || fail "$overlay: containers without memory requests/limits or cpu requests: $missing"
}

check_routes() {
  local overlay="$1" json="$2" host
  for host in portal engine control tasklist keycloak mailpit; do
    jq -e --arg h "$host.apps-crc.testing" 'any(.[]; .kind == "Route" and .spec.host == $h and (.spec.path // "/") == "/"
      and .spec.tls.termination == "edge" and .spec.tls.insecureEdgeTerminationPolicy == "Redirect")' \
      <<<"$json" >/dev/null || fail "$overlay: no edge-TLS Route for $host.apps-crc.testing"
  done
}

check_structure() {
  local overlay="$1" manifests="$2" output
  # Kubernetes kinds against the upstream schemas, OpenShift kinds against the CRD catalog where it has them;
  # kinds without any schema are reported as skipped, not failed.
  if ! output="$(docker run --rm -i "$KUBECONFORM_IMAGE" -strict -summary -ignore-missing-schemas \
      -schema-location default \
      -schema-location 'https://raw.githubusercontent.com/datreeio/CRDs-catalog/main/{{.Group}}/{{.ResourceKind}}_{{.ResourceAPIVersion}}.json' \
      - <<<"$manifests" 2>&1)"; then
    fail "$overlay: kubeconform: $output"
  else
    echo "$overlay: $output"
  fi
}

# FROM lines (also those of later stages) must name a registry: docker.io/library/alpine, not alpine.
check_base_images() {
  local dockerfile reference
  for image in $BUILT_IMAGES; do
    dockerfile="$example_root/$image/Dockerfile"
    [[ -f "$dockerfile" ]] || { fail "$image/Dockerfile is missing"; continue; }
    while read -r reference; do
      [[ "$reference" =~ ^[a-z0-9.-]+\.[a-z]+(:[0-9]+)?/[a-z0-9._/-]+(:[A-Za-z0-9._-]+|@sha256:[0-9a-f]{64})$ ]] ||
        fail "$image/Dockerfile: base image $reference is not a fully qualified, tagged reference"
    done < <(awk 'toupper($1) == "FROM" { for (i = 2; i <= NF; i++) if ($i !~ /^--/) { print $i; break } }' "$dockerfile")
  done
}

check_base_images

for overlay in demo lean; do
  if ! manifests="$(render "$overlay")"; then
    fail "$overlay: kustomize build failed"
    continue
  fi
  json="$(as_json <<<"$manifests")"
  case "$overlay" in
    demo) check_replicas "$overlay" "$json" "engine=2 flowset-control=2 flowset-tasklist=2 keycloak=2" ;;
    lean) check_replicas "$overlay" "$json" "engine=2 flowset-control=1 flowset-tasklist=2 keycloak=1" ;;
  esac
  check_replicas "$overlay" "$json" "portal=1 worker-java=1 worker-bash=1 mailpit=1 postgres=1"
  check_images "$overlay" "$json"
  check_resources "$overlay" "$json"
  check_routes "$overlay" "$json"
  check_structure "$overlay" "$manifests"
done

if ((failures > 0)); then
  echo "render-test: $failures failure(s)" >&2
  exit 1
fi
echo "render-test: OK (demo 2/2/2/2, lean 2/1/2/1; images pinned; base images qualified; routes; resources; structure)"
