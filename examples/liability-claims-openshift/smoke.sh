#!/usr/bin/env bash
# Smoke check of the deployment in project "capitol" (run by deploy.sh, or on its own while logged in with oc):
#   1. every Route answers (portal, engine, Flowset Control, Flowset Tasklist and its /engine-rest, Keycloak, Mailpit);
#   2. the cluster reaches Ollama on the Mac, which has both models;
#   3. one claim runs to EndEvent_Settled: the claim is stored in the portal database (as the portal does after a
#      report), the process is started as demo directly before Gateway_Coverage with a preset classification (the
#      model's part, as the integration tests do), and the review is settled as the responsible case handler; then
#      the payment record and the settlement mail are checked.
#
# The Routes carry OpenShift Local's self-signed router certificate, so curl does not verify it (-k).
#
#   ./smoke.sh
set -euo pipefail

DOMAIN="apps-crc.testing"
ENGINE="https://engine.$DOMAIN/engine-rest"
MAILPIT="https://mailpit.$DOMAIN"
PASSWORD="capitol"
TIMEOUT_SECONDS=180

failures=0
ok() { echo "  ok   $*"; }
fail() {
  echo "  FAIL $*" >&2
  failures=$((failures + 1))
}

# curl against a Route; prints the body, the status code is checked by the caller with -w.
route() {
  curl -ksS --max-time 20 "$@"
}

# check_route <what> <url> <expected status> [text the body must contain]
check_route() {
  local what="$1" url="$2" expected="$3" text="${4:-}" body status
  body="$(route -w '\n%{http_code}' "$url" || true)"
  status="${body##*$'\n'}"
  body="${body%$'\n'*}"
  if [[ "$status" != "$expected" ]]; then
    fail "$what: $url answered $status, expected $expected"
  elif [[ -n "$text" && "$body" != *"$text"* ]]; then
    fail "$what: $url does not contain '$text'"
  else
    ok "$what ($url)"
  fi
}

# engine <user> <password> <curl args...>: the engine REST API as a realm user.
engine() {
  local user="$1" password="$2"
  shift 2
  route -f -u "$user:$password" -H 'Content-Type: application/json' "$@"
}

# psql in the PostgreSQL pod as the superuser.
sql() {
  oc exec statefulset/postgres -- psql -U postgres -d capitol -v ON_ERROR_STOP=1 -qtAc "$1"
}

# await <description> <command...>: runs the command every 2 s until it succeeds or TIMEOUT_SECONDS pass.
await() {
  local what="$1" deadline=$((SECONDS + TIMEOUT_SECONDS))
  shift
  until "$@"; do
    if ((SECONDS >= deadline)); then
      fail "$what (not within ${TIMEOUT_SECONDS} s)"
      return 1
    fi
    sleep 2
  done
}

echo "Routes"
# The portal reads Keycloak's discovery document through the internal Service and sends browsers to the Route.
login_redirect="$(route -o /dev/null -w '%{http_code} %{redirect_url}' "https://portal.$DOMAIN/oauth2/authorization/keycloak" || true)"
if [[ "$login_redirect" == "302 https://keycloak.$DOMAIN/realms/capitol/protocol/openid-connect/auth?"* ]]; then
  ok "Portal sends to the Keycloak login (https://portal.$DOMAIN)"
else
  fail "Portal: login redirect is '$login_redirect', expected 302 to https://keycloak.$DOMAIN/realms/capitol/..."
fi
check_route "Keycloak realm" "https://keycloak.$DOMAIN/realms/capitol" 200 '"realm":"capitol"'
check_route "Engine" "$ENGINE/engine" 200 '"name":"default"'
check_route "Flowset Control" "https://control.$DOMAIN/actuator/health" 200 '"UP"'
check_route "Flowset Tasklist" "https://tasklist.$DOMAIN/env.js" 200 'OPERATON'
check_route "Engine on the Tasklist's origin" "https://tasklist.$DOMAIN/engine-rest/engine" 200 '"name":"default"'
check_route "Mailpit" "$MAILPIT/api/v1/info" 200 'Version'

echo "Ollama from the cluster"
ollama_url="$(oc get configmap capitol-config -o jsonpath='{.data.OLLAMA_BASE_URL}')"
ollama_url="${ollama_url%/}"
ollama_url="${ollama_url%/v1}"
for model in "$(oc get configmap capitol-config -o jsonpath='{.data.LLM_TEXT_MODEL}')" \
  "$(oc get configmap capitol-config -o jsonpath='{.data.LLM_VISION_MODEL}')"; do
  # The Bash worker image has curl and jq; its pod reaches the Mac like the engine's. The script runs in the pod
  # and gets URL and model as arguments, so its quoting is single on purpose.
  # shellcheck disable=SC2016
  if oc exec deploy/worker-bash -- sh -c 'curl -fsS --max-time 10 "$1/api/tags" | jq -e --arg m "$2" "any(.models[]; .name == \$m)" >/dev/null' \
    sh "$ollama_url" "$model"; then
    ok "model $model at $ollama_url"
  else
    fail "model $model not available at $ollama_url from the cluster (crc config get host-network-access? ollama pull $model?)"
  fi
done

echo "One claim to EndEvent_Settled"
claim="$(sql "insert into portal.claim (claim_number, policy_number, holder_username, incident_date, description, stated_amount)
  values ('CLM-' || to_char(now(), 'YYYY') || '-' || lpad(nextval('portal.claim_number_seq')::text, 6, '0'),
          'PHV-100001', 'pwagner', current_date, 'Rauchtest: Beim Umzug ist ein geliehener Fernseher heruntergefallen.', 850)
  returning claim_number")"
echo "  claim $claim (pwagner, PHV-100001)"

start="$(jq -n --arg claim "$claim" --arg url "https://portal.$DOMAIN/claims/$claim" '
  def s($v): {value: $v, type: "String"};
  {
    businessKey: $claim,
    variables: {
      claimNumber: s($claim), policyNumber: s("PHV-100001"), policyholderName: s("Petra Wagner"),
      policyholderEmail: s("pwagner@example.org"), incidentDate: s(now | strftime("%Y-%m-%d")),
      claimDescription: s("Rauchtest: Beim Umzug ist ein geliehener Fernseher heruntergefallen."),
      statedAmount: {value: 850, type: "Long"}, portalClaimUrl: s($url)
    },
    startInstructions: [{
      type: "startBeforeActivity", activityId: "Gateway_Coverage",
      variables: {
        claimType: s("third_party_property"), coverage: s("guaranteed"),
        coverageReasoning: s("Rauchtest: Sachschaden an fremdem Eigentum, gedeckt.")
      }
    }]
  }')"
if ! instance="$(engine demo demo -X POST -d "$start" "$ENGINE/process-definition/key/liability-claim/start" | jq -r .id)"; then
  fail "starting liability-claim for $claim as demo"
  echo "smoke: $failures failure(s)" >&2
  exit 1
fi
echo "  instance $instance"

review_task() {
  task="$(engine bheisterkamp "$PASSWORD" \
    "$ENGINE/task?processInstanceId=$instance&taskDefinitionKey=Task_ReviewClaim" | jq -r '.[0].id // empty')"
  [[ -n "$task" ]]
}
if await "review task for bheisterkamp (sb-sachschaden)" review_task; then
  ok "review task $task reached bheisterkamp"
  engine bheisterkamp "$PASSWORD" -X POST -d '{"userId":"bheisterkamp"}' "$ENGINE/task/$task/claim" >/dev/null
  engine bheisterkamp "$PASSWORD" -X POST \
    -d '{"variables":{"reviewDecision":{"value":"settle"},"settledAmount":{"value":850,"type":"Long"}}}' \
    "$ENGINE/task/$task/submit-form" >/dev/null
  ok "settled with 850 EUR"

  settled() {
    engine demo demo "$ENGINE/history/activity-instance?processInstanceId=$instance&activityId=EndEvent_Settled&finished=true" |
      jq -e 'length == 1' >/dev/null
  }
  await "instance ends in EndEvent_Settled" settled && ok "instance ended in EndEvent_Settled"

  payment="$(sql "select count(*) || ':' || coalesce(max(amount), -1) from portal.payment where claim_number = '$claim'")"
  if [[ "$payment" == "1:850" ]]; then
    ok "one payment of 850 EUR recorded"
  else
    fail "payments of $claim: $payment, expected 1:850"
  fi

  settlement_mail() {
    route -f "$MAILPIT/api/v1/search?query=$claim" |
      jq -e 'any(.messages[]; (.To[].Address == "pwagner@example.org") and (.Subject | contains("Regulierung")))' >/dev/null
  }
  await "settlement mail to pwagner@example.org in Mailpit" settlement_mail && ok "settlement mail in Mailpit"
fi

if ((failures > 0)); then
  echo "smoke: $failures failure(s)" >&2
  exit 1
fi
echo "smoke: OK"
