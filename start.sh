#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

if ! docker info >/dev/null 2>&1; then
  if [[ "$(uname -s)" == Darwin ]] && command -v open >/dev/null; then
    open -a Docker
  fi
  for attempt in {1..30}; do
    if docker info >/dev/null 2>&1; then break; fi
    sleep 2
  done
  docker info >/dev/null 2>&1 || { echo "Docker 未就绪，请先启动 Docker。"; exit 1; }
fi

if [[ ! -f .env ]]; then
  (
    umask 077
    set -o noclobber
    {
      printf 'FINANCE_PORT=18083\n'
      for key in FINANCE_ADMIN_PASSWORD FINANCE_APP_PASSWORD FINANCE_READER_PASSWORD FINANCE_ANALYST_TOKEN FINANCE_REVIEWER_TOKEN; do
        printf '%s=%s\n' "$key" "$(openssl rand -hex 32)"
      done
    } > .env
  )
fi

docker compose up --detach --build
port=$(docker compose port api 8080 | awk -F: '{print $NF}')
url="http://127.0.0.1:${port}"
for attempt in {1..40}; do
  if curl -fsS --max-time 2 "$url/actuator/health" >/dev/null 2>&1; then
    printf '财数智查后端已就绪  %s\n' "$url"
    exit 0
  fi
  sleep 2
done
docker compose logs --tail 40 api
echo "后端健康检查超时。"
exit 1
