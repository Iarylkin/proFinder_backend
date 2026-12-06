#!/usr/bin/env bash
# Analyses the code with the local SonarQube (docker-compose profile "sonar") and prints the address of the report.
# First run: waits for the server, replaces the default admin password and keeps a token in .sonar-token (ignored by git).
#   docker-compose --profile sonar up -d sonarqube
#   ./scripts/sonar-local.sh
set -euo pipefail

cd "$(dirname "$0")/.."
HOST="${SONAR_LOCAL_URL:-http://localhost:9000}"
PROJECT="${SONAR_LOCAL_PROJECT:-profinder-local}"
ADMIN_PASSWORD="${SONAR_LOCAL_PASSWORD:-Profinder-local-1}"
TOKEN_FILE=.sonar-token

echo "Waiting for SonarQube at $HOST ..."
for _ in $(seq 1 90); do
  if curl -fs "$HOST/api/system/status" | grep -q '"status":"UP"'; then break; fi
  sleep 5
done
curl -fs "$HOST/api/system/status" | grep -q '"status":"UP"' || { echo "SonarQube is not up" >&2; exit 1; }

if [ ! -s "$TOKEN_FILE" ]; then
  # a fresh server still has admin/admin, an already prepared one has the password set below
  curl -fs -u admin:admin -X POST "$HOST/api/users/change_password" \
    --data-urlencode "login=admin" --data-urlencode "previousPassword=admin" \
    --data-urlencode "password=$ADMIN_PASSWORD" >/dev/null || true
  curl -fs -u "admin:$ADMIN_PASSWORD" -X POST "$HOST/api/user_tokens/revoke" --data-urlencode "name=profinder-local" >/dev/null || true
  curl -fs -u "admin:$ADMIN_PASSWORD" -X POST "$HOST/api/user_tokens/generate" --data-urlencode "name=profinder-local" \
    | sed -n 's/.*"token":"\([^"]*\)".*/\1/p' > "$TOKEN_FILE"
  [ -s "$TOKEN_FILE" ] || { rm -f "$TOKEN_FILE"; echo "Could not make a token: wrong admin password?" >&2; exit 1; }
fi

# SonarCloud needs an organization, a local server does not: the properties of the pom are replaced here
mvn -B clean verify sonar:sonar \
  -Dsonar.host.url="$HOST" \
  -Dsonar.token="$(cat "$TOKEN_FILE")" \
  -Dsonar.organization= \
  -Dsonar.projectKey="$PROJECT" \
  -Dsonar.projectName="ProFinder (local)"

echo "Report: $HOST/dashboard?id=$PROJECT  (login admin, password $ADMIN_PASSWORD)"
