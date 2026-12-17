#!/usr/bin/env bash
# Removes the Capitol platform from OpenShift Local: deletes project "capitol" with everything in it (database volume
# included). With --stop the cluster is stopped afterwards (the VM stays on /Volumes/SSD990 for the next deploy.sh;
# "crc delete" would remove it).
#
#   ./teardown.sh [--stop]
set -euo pipefail

PROJECT=capitol
stop=false
case "${1:-}" in
  "") ;;
  --stop) stop=true ;;
  *)
    echo "usage: teardown.sh [--stop]" >&2
    exit 2
    ;;
esac

command -v crc >/dev/null || { echo "teardown.sh: crc not found" >&2; exit 1; }

if [[ "$(crc status -o json 2>/dev/null | jq -r '.openshiftStatus // empty' 2>/dev/null || true)" == "Running" ]]; then
  eval "$(crc oc-env)"
  if oc get project "$PROJECT" >/dev/null 2>&1; then
    oc delete project "$PROJECT" --wait=true
    echo "Project $PROJECT deleted."
  else
    echo "Project $PROJECT does not exist (or you are not logged in: oc login -u developer)."
  fi
else
  echo "The cluster is not running; nothing to delete."
fi

if [[ "$stop" == true ]]; then
  crc stop
fi
