#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

port=$(docker compose port api 8080 | awk -F: '{print $NF}')
base="http://127.0.0.1:${port}"
analyst=$(awk -F= '$1 == "FINANCE_ANALYST_TOKEN" {print $2}' .env)
reviewer=$(awk -F= '$1 == "FINANCE_REVIEWER_TOKEN" {print $2}' .env)
key="check-$(openssl rand -hex 12)"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

request() {
  local expected="$1" token="$2" route="$3"
  shift 3
  local code
  code=$(curl -sS --max-time 15 -D "$work/headers" -o "$work/body" -w '%{http_code}' \
    -H "Authorization: Bearer $token" "$@" "$base$route")
  if [[ "$code" != "$expected" ]]; then
    printf '%s 预期 HTTP %s，实际 %s\n' "$route" "$expected" "$code" >&2
    cat "$work/body" >&2
    exit 1
  fi
  grep -qi '^X-Request-Id: ' "$work/headers"
}

post() {
  local expected="$1" token="$2" request_key="$3" payload="$4"
  request "$expected" "$token" /api/v1/queries \
    -H "Idempotency-Key: $request_key" -H 'Content-Type: application/json' -d "$payload"
}

case_json() {
  jq -cn --arg ledger "$1" --arg code "$2" \
    '{question:"资产原值",ledger:$ledger,period:"2025-06",assetCode:$code}'
}

curl -fsS "$base/actuator/health" | jq -e '.status == "UP"' >/dev/null
request 401 wrong /api/v1/me
jq -e '.code == "AUTHENTICATION_REQUIRED"' "$work/body" >/dev/null
request 200 "$analyst" /api/v1/catalog/releases/active
release=$(jq -er '.releaseId' "$work/body")
request 403 "$analyst" /api/v1/governance/catalog/evidence/pending
request 200 "$reviewer" /api/v1/governance/catalog/evidence/pending
jq -e 'type == "array" and length > 0' "$work/body" >/dev/null
echo 'PASS 身份和发布目录'

post 201 "$analyst" "$key" "$(case_json L001 A001)"
jq -e --arg release "$release" '.status == "SUCCEEDED" and .releaseId == $release and .result.originalValue == 120000 and .result.source == "mock_period_override" and (.evidence | length > 0) and (.evidenceStatus.customerReconciled == false)' "$work/body" >/dev/null
id=$(jq -er .id "$work/body")
post 201 "$analyst" "$key" "$(case_json L001 A001)"
jq -e --arg id "$id" '.id == $id' "$work/body" >/dev/null
grep -qi '^Idempotency-Replayed: true' "$work/headers"
post 409 "$analyst" "$key" "$(case_json L001 A002)"
jq -e '.code == "IDEMPOTENCY_KEY_REUSED"' "$work/body" >/dev/null
request 200 "$analyst" "/api/v1/queries/$id"
jq -e --arg id "$id" '.id == $id and .result.originalValue == 120000' "$work/body" >/dev/null
request 404 "$reviewer" "/api/v1/queries/$id"
echo 'PASS 原值覆盖、幂等及同主体回读'

post 201 "$analyst" "$key-base" "$(case_json L001 A002)"
jq -e '.result.originalValue == 80000 and .result.source == "mock_card_base"' "$work/body" >/dev/null
post 201 "$analyst" "$key-equal" "$(case_json L001 A003)"
jq -e '.result.originalValue == 60000 and .result.source == "mock_card_base"' "$work/body" >/dev/null
post 201 "$analyst" "$key-null" "$(case_json L001 A004)"
jq -e '.result.originalValue == 0 and .result.source == "mock_period_override"' "$work/body" >/dev/null
post 404 "$analyst" "$key-notfound" "$(case_json L001 Z999)"
jq -e '.status == "NO_DATA" and .code == "ASSET_NOT_FOUND" and .result == null' "$work/body" >/dev/null
echo 'PASS 主表来源、阈值边界、空值与无结果'

post 200 "$analyst" "$key-clarify" '{"question":"资产原值","ledger":"L001"}'
jq -e '.status == "NEEDS_CLARIFICATION" and (.clarifications | length == 2)' "$work/body" >/dev/null
post 403 "$analyst" "$key-deny" "$(case_json L002 A001)"
jq -e '.code == "FORBIDDEN_LEDGER"' "$work/body" >/dev/null
post 201 "$reviewer" "$key-allowed" "$(case_json L002 A001)"
jq -e '.result.originalValue == 350000' "$work/body" >/dev/null
post 400 "$analyst" "$key-unknown" '{"question":"资产原值","sql":"SELECT 1"}'
jq -e '.code == "INVALID_REQUEST"' "$work/body" >/dev/null
post 503 "$analyst" "$key-task" "$(case_json L001 A001 | jq -c '.kind = "ASSET_CARD_TASK"')"
jq -e '.status == "FAILED" and .code == "IF09_NOT_CONFIGURED" and .result == null' "$work/body" >/dev/null
echo 'PASS 条件澄清、账簿限制、请求白名单与 IF09 拒绝'

privileges=$(docker compose exec -T postgres psql -X -v ON_ERROR_STOP=1 -U postgres -d finance_mock -At <<'SQL'
SELECT has_table_privilege('finance_reader', 'sandbox.asset_original_value', 'SELECT'),
       has_table_privilege('finance_reader', 'sandbox.asset_original_value', 'UPDATE'),
       has_table_privilege('finance_reader', 'sandbox.asset_original_value_fixture', 'SELECT'),
       has_database_privilege('finance_reader', 'finance_control', 'CONNECT'),
       has_database_privilege('finance_app', 'finance_mock', 'CONNECT');
SQL
)
[[ "$privileges" == 't|f|f|f|f' ]]
echo 'PASS 业务库只读视图与跨库权限隔离'
