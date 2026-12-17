#!/usr/bin/env bash
# Brings up the Capitol platform on OpenShift Local (CRC) in project "capitol" and checks it with smoke.sh.
# Idempotent: a second run reuses the running cluster, rebuilds the four images, applies the manifests again and
# restarts what was rebuilt.
#
#   ./deploy.sh [--lean] [--pull-secret-file <file>]
#
#   --lean                 overlay "lean": Keycloak and Flowset Control once instead of twice (tight memory)
#   --pull-secret-file     your OpenShift Local pull secret (https://console.redhat.com/openshift/create/local),
#                          needed for the first "crc start" only; also read from CRC_PULL_SECRET_FILE. The secret
#                          is passed to crc and never stored by this script.
#
# Needs: crc (OpenShift Local), JDK 21 (the Maven wrapper builds the artifacts), Ollama on this Mac (on localhost, as
# installed) with the models of openshift/base/config.yaml.
#
# Optional, to keep the large data off the internal disk (environment, or an untracked .deploy.env next to this
# script, see .deploy.env.example; the environment wins):
#   CRC_DATA_DIR        the CRC VM lives there: ~/.crc is linked to it; stops if its volume is not mounted
#   OLLAMA_MODELS_DIR   stops unless Ollama keeps its models there
# Without them nothing is relocated and the models' location is not checked.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")"

crc_data_dir="${CRC_DATA_DIR:-}"
ollama_models_dir="${OLLAMA_MODELS_DIR:-}"
if [[ -f .deploy.env ]]; then
  # shellcheck source=/dev/null
  source ./.deploy.env
fi
CRC_DATA_DIR="${crc_data_dir:-${CRC_DATA_DIR:-}}"
OLLAMA_MODELS_DIR="${ollama_models_dir:-${OLLAMA_MODELS_DIR:-}}"

PROJECT=capitol
BUILT_IMAGES=(engine portal worker-java worker-bash)
DEPLOYMENTS=(keycloak engine flowset-control flowset-tasklist portal worker-java worker-bash mailpit)

overlay=demo
pull_secret_file="${CRC_PULL_SECRET_FILE:-}"
while (($# > 0)); do
  case "$1" in
    --lean) overlay=lean ;;
    --pull-secret-file)
      [[ $# -ge 2 ]] || { echo "deploy.sh: --pull-secret-file needs a file" >&2; exit 2; }
      pull_secret_file="$2"
      shift
      ;;
    -h | --help)
      sed -n '2,21p' "$0"
      exit 0
      ;;
    *)
      echo "deploy.sh: unknown argument $1 (see --help)" >&2
      exit 2
      ;;
  esac
  shift
done

die() {
  echo "deploy.sh: $*" >&2
  exit 1
}
step() { printf '\n==> %s\n' "$*"; }
warn() { echo "WARNING: $*" >&2; }

# Stops unless the volume holding DIR is there: below /Volumes/<name> that volume must be mounted (an unmounted
# volume's path would land on the internal disk), elsewhere the parent directory must exist. Never falls back.
require_volume() { # require_volume VARIABLE DIR
  local dir="$2" volume
  [[ "$dir" == /* ]] || die "$1 must be an absolute path: $dir"
  if [[ "$dir" == /Volumes/*/* ]]; then
    volume="/Volumes/$(cut -d/ -f3 <<<"$dir")"
    mount | grep -F " on $volume " >/dev/null || die "$1 is $dir, but $volume is not mounted; mount it first."
  else
    [[ -d "$(dirname "$dir")" ]] || die "$1 is $dir, but $(dirname "$dir") does not exist."
  fi
}

# --- Prerequisites ---------------------------------------------------------------------------------------------

step "Checking prerequisites"

command -v crc >/dev/null || die "crc not found: install OpenShift Local (https://developers.redhat.com/products/openshift-local)."
command -v jq >/dev/null || die "jq not found."

if [[ -n "$CRC_DATA_DIR" ]]; then
  require_volume CRC_DATA_DIR "$CRC_DATA_DIR"
  if [[ -L "$HOME/.crc" ]]; then
    [[ "$(readlink "$HOME/.crc")" == "$CRC_DATA_DIR" ]] ||
      die "$HOME/.crc points to $(readlink "$HOME/.crc"), expected CRC_DATA_DIR $CRC_DATA_DIR."
  elif [[ -e "$HOME/.crc" ]]; then
    die "$HOME/.crc is a directory, not a link to CRC_DATA_DIR; move it there and link it:" \
      "ln -s $CRC_DATA_DIR $HOME/.crc"
  else
    mkdir -p "$CRC_DATA_DIR"
    ln -s "$CRC_DATA_DIR" "$HOME/.crc"
    echo "Linked $HOME/.crc -> $CRC_DATA_DIR"
  fi
fi

if command -v colima >/dev/null && colima status >/dev/null 2>&1; then
  warn "Colima is running and holds its memory (8 GB); the cluster needs 16 GB. Stop it with: colima stop"
fi

# Ollama runs on the Mac and stays on localhost: the pods reach it as host.crc.testing, which OpenShift Local's user
# network (gvproxy) forwards to the Mac's 127.0.0.1 once host-network-access is on (set below). Nothing is opened to
# the local network.
command -v ollama >/dev/null || die "ollama not found: install Ollama (https://ollama.com/download)."
curl -fsS --max-time 5 http://127.0.0.1:11434/api/tags >/dev/null 2>&1 ||
  die "Ollama does not answer on 127.0.0.1:11434: start the Ollama app."
if [[ -n "$OLLAMA_MODELS_DIR" ]]; then
  require_volume OLLAMA_MODELS_DIR "$OLLAMA_MODELS_DIR"
  models_dir="$(launchctl getenv OLLAMA_MODELS 2>/dev/null || true)"
  models_dir="${models_dir:-$HOME/.ollama/models}"
  wanted="$(cd "$OLLAMA_MODELS_DIR" 2>/dev/null && pwd -P)" ||
    die "OLLAMA_MODELS_DIR $OLLAMA_MODELS_DIR does not exist."
  [[ "$(cd "$models_dir" 2>/dev/null && pwd -P)" == "$wanted" ]] ||
    die "Ollama keeps its models in $models_dir, not in OLLAMA_MODELS_DIR $OLLAMA_MODELS_DIR." \
      "Point it there (launchctl setenv OLLAMA_MODELS ..., restart the app)."
fi
pulled="$(ollama list | awk 'NR > 1 { print $1 }')"
while read -r model; do
  grep -xF "$model" <<<"$pulled" >/dev/null || die "Ollama model $model is missing: ollama pull $model"
done < <(sed -nE 's/^ *LLM_(TEXT|VISION)_MODEL: *//p' openshift/base/config.yaml)

# --- Cluster ---------------------------------------------------------------------------------------------------

step "OpenShift Local: 16 GB, 6 CPUs, access to the host's localhost (Ollama)"
crc config set memory 16384 >/dev/null
crc config set cpus 6 >/dev/null
host_network_access_before="$(crc config get host-network-access 2>/dev/null || true)"
crc config set host-network-access true >/dev/null
# Without a recorded answer, crc setup asks interactively whether to send usage data; the answer here is no.
telemetry="$(crc config get consent-telemetry 2>/dev/null || true)"
grep -Eq '(yes|no)$' <<<"$telemetry" || crc config set consent-telemetry no >/dev/null
crc setup --check-only >/dev/null 2>&1 || crc setup

status="$(crc status -o json 2>/dev/null || true)"
if [[ "$(jq -r '.crcStatus // empty' <<<"$status" 2>/dev/null)" == "Running" && "$host_network_access_before" != *true ]]; then
  die "host-network-access was just switched on; it takes effect when the VM starts. Run: crc stop && ./deploy.sh"
fi
if [[ "$(jq -r '.openshiftStatus // empty' <<<"$status" 2>/dev/null)" != "Running" ]]; then
  step "Starting the cluster (takes several minutes)"
  if [[ -n "$pull_secret_file" ]]; then
    [[ -r "$pull_secret_file" ]] || die "pull secret $pull_secret_file is not readable."
    crc start --pull-secret-file "$pull_secret_file"
  else
    crc start
  fi
fi

eval "$(crc oc-env)"
command -v oc >/dev/null || die "oc not found after crc oc-env."

step "Logging in as developer, project $PROJECT"
credentials="$(crc console --credentials -o json)"
api_url="$(jq -r '.clusterConfig.url' <<<"$credentials")"
developer_password="$(jq -r '.clusterConfig.developerCredentials.password' <<<"$credentials")"
oc login -u developer -p "$developer_password" "$api_url" </dev/null >/dev/null
oc get project "$PROJECT" >/dev/null 2>&1 || oc new-project "$PROJECT" --display-name="Capitol Versicherung AG" >/dev/null
oc project "$PROJECT" >/dev/null

# --- Images ----------------------------------------------------------------------------------------------------

step "Building the artifacts"
./mvnw -B -ntp package -DskipTests

redeploy=false
oc get deployment engine >/dev/null 2>&1 && redeploy=true

step "Building the images in the cluster"
oc apply -k "openshift/overlays/$overlay" -l app.kubernetes.io/component=image-build
contexts="$(mktemp -d)"
trap 'rm -rf "$contexts"' EXIT
for image in "${BUILT_IMAGES[@]}"; do
  # The build context is what the Dockerfile copies: the module directory without its sources and build output,
  # plus what Maven staged in <module>/target/docker (rooted at the example root, like "docker build -f").
  context="$contexts/$image"
  mkdir "$context"
  tar -cf - --exclude "$image/src" --exclude "$image/target" --exclude "$image/build" "$image" | tar -xf - -C "$context"
  if [[ "$image" != worker-bash ]]; then
    [[ -d "$image/target/docker" ]] || die "$image/target/docker is missing; the Maven build did not stage it."
    tar -cf - "$image/target/docker" | tar -xf - -C "$context"
  fi
  echo "--- $image"
  oc start-build "$image" --from-dir="$context" --follow --wait
done

# --- Platform --------------------------------------------------------------------------------------------------

step "Applying openshift/overlays/$overlay"
oc apply -k "openshift/overlays/$overlay"
if [[ "$redeploy" == true ]]; then
  # The Deployments reference the images by tag; new pods resolve the tag to the image just built.
  for image in "${BUILT_IMAGES[@]}"; do
    oc rollout restart "deployment/$image"
  done
fi

step "Waiting for the rollouts"
oc rollout status statefulset/postgres --timeout=10m
for deployment in "${DEPLOYMENTS[@]}"; do
  oc rollout status "deployment/$deployment" --timeout=15m
done

step "Smoke check"
./smoke.sh

cat <<EOF

The Capitol platform runs in project $PROJECT (overlay $overlay). The certificates are OpenShift Local's own; accept
them in the browser once per host.

  Portal (policyholders)       https://portal.apps-crc.testing
  Flowset Tasklist (staff)     https://tasklist.apps-crc.testing
  Flowset Control (admin)      https://control.apps-crc.testing
  Mailpit (all mails)          https://mailpit.apps-crc.testing
  Keycloak (admin / admin)     https://keycloak.apps-crc.testing
  Engine REST API              https://engine.apps-crc.testing/engine-rest
  OpenShift console            $(crc console --url 2>/dev/null || echo "crc console --url") (developer / $developer_password)

Users (password capitol unless noted):
  Policyholders                pwagner (policy PHV-100001), mkoenig (PHV-100002), sbecker (PHV-100003, expired)
  Case handlers                bheisterkamp (Sachschaden), usteinke (Mietsache), tsteinke (Personenschaden),
                               eburstedt (Schlüssel/Vermögen), jschirrmann (Sonstiges)
  Department head              bstromberg
  Administrator                demo / demo
EOF
