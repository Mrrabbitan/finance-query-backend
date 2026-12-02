#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

if [[ ! -f .env ]]; then
  echo "请先运行 ./start.sh。"
  exit 1
fi
port=$(docker compose port api 8080 | awk -F: '{print $NF}')
base="http://127.0.0.1:${port}"
token=$(awk -F= '$1 == "FINANCE_ANALYST_TOKEN" {print $2}' .env)
auth=(-H "Authorization: Bearer ${token}")
key="asset-demo-$(date +%s)-$(openssl rand -hex 8)"

echo '当前身份'
curl -fsS "${auth[@]}" "$base/api/v1/me" | jq .
echo '已发布口径'
curl -fsS "${auth[@]}" "$base/api/v1/catalog/releases/active" | jq .
echo '资产原值'
curl -fsS "${auth[@]}" -H 'Content-Type: application/json' -H "Idempotency-Key: $key" \
  -d '{"question":"资产原值","ledger":"L001","period":"2025-06","assetCode":"A001"}' \
  "$base/api/v1/queries" | jq .
