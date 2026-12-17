#!/usr/bin/env bash
# Capitol Bash worker: serves the topic "photo-check" with the Bash external task client.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")"
# shellcheck source=/dev/null
source ./operaton-etc.sh

ETC_BASE_URL="${ENGINE_REST_URL:?ENGINE_REST_URL is not set}"
ETC_USERNAME="${ENGINE_USER:?ENGINE_USER is not set}"
ETC_PASSWORD="${ENGINE_PASSWORD:?ENGINE_PASSWORD is not set}"
# The handler needs the portal and Ollama settings, not the engine credentials.
unset ENGINE_USER ENGINE_PASSWORD
: "${PORTAL_INTERNAL_URL:?PORTAL_INTERNAL_URL is not set}"
: "${PORTAL_INTERNAL_TOKEN:?PORTAL_INTERNAL_TOKEN is not set}"

# A vision model on a CPU needs minutes per photo: the lock (renewed while the handler runs) outlasts one attempt.
# Three attempts in all, PHOTO_CHECK_RETRY_TIMEOUT ms (default 10 s) apart; the third failure raises the incident.
etc_subscribe photo-check ./handlers/photo-check.sh \
  --vars claimNumber,claimDescription --retries 3 --lock-duration 120000 \
  --retry-timeout "${PHOTO_CHECK_RETRY_TIMEOUT:-10000}"

echo "Bash worker started: topic photo-check on ${ETC_BASE_URL}"
etc_run
