#!/usr/bin/env bash
# Create the PostgreSQL -> Kafka pipeline. Safe to re-run: existing names are reused.
#
# Differs from the other platform examples in one way: every call carries a
# bearer token. With IAM enabled the conductor rejects anonymous requests with
# 401, so the script signs in to Keycloak first.
set -euo pipefail

cd "$(dirname "$0")"
source ./env.sh

if ! command -v jq >/dev/null 2>&1; then
  echo "jq is required" >&2
  exit 1
fi

echo ">>> Signing in to Keycloak as ${SEED_USER}..."
# Direct access grant (username/password) is enabled on the stage client purely
# so scripts can get a token without a browser. The UI itself uses the
# Authorization Code + PKCE flow instead.
TOKEN=$(curl -sS -X POST "${ISSUER}/protocol/openid-connect/token" \
  -d grant_type=password -d client_id=stage \
  --data-urlencode "username=${SEED_USER}" \
  --data-urlencode "password=${SEED_USER}" \
  | jq -r '.access_token // empty')

if [[ -z "$TOKEN" ]]; then
  echo "Could not obtain an access token from ${ISSUER}" >&2
  echo "Run ./verify-realm.sh https://keycloak to find out why." >&2
  exit 1
fi

# Fail loudly here rather than on an opaque 401 later: without the audience
# mapper the token is valid but the conductor refuses every request.
AUD=$(printf '%s' "$TOKEN" | cut -d. -f2 | python3 -c '
import base64, json, sys
p = sys.stdin.read().strip()
claims = json.loads(base64.urlsafe_b64decode(p + "=" * (-len(p) % 4)))
aud = claims.get("aud", [])
print(",".join(aud if isinstance(aud, list) else [aud]))
')
if ! printf '%s' "$AUD" | tr ',' '\n' | grep -qx conductor; then
  echo "Token audience is [${AUD}], expected it to contain 'conductor'." >&2
  echo "The conductor-audience mapper on the stage client is missing." >&2
  exit 1
fi
echo "Token acquired (aud=${AUD})"

AUTH=(-H "Authorization: Bearer ${TOKEN}")

echo ">>> Waiting for the conductor API..."
ready=0
for _ in $(seq 1 60); do
  if curl -sf -o /dev/null "${AUTH[@]}" "${HOST}/api/pipelines"; then
    ready=1
    break
  fi
  sleep 2
done
if [[ "$ready" -ne 1 ]]; then
  echo "Conductor API did not become ready at ${HOST}/api/pipelines" >&2
  exit 1
fi

id_by_name() {
  local collection="$1"
  local name="$2"
  curl -sf "${AUTH[@]}" "${HOST}/api/${collection}" \
    | jq -r --arg name "$name" '[.[] | select(.name == $name) | .id][0] // empty'
}

require_id() {
  local label="$1"
  local id="$2"
  if [[ -z "$id" || "$id" == "null" ]]; then
    echo "Failed to resolve id for ${label}" >&2
    exit 1
  fi
}

create_named() {
  local collection="$1"
  local file="$2"
  local name="$3"
  local existing
  existing=$(id_by_name "$collection" "$name")
  if [[ -n "$existing" ]]; then
    echo "Reusing ${collection}/${name} id=${existing}" >&2
    echo "$existing"
    return
  fi
  echo "Creating ${collection}/${name}" >&2
  curl -sf -X POST "${HOST}/api/${collection}" \
    "${AUTH[@]}" \
    -H "Content-Type: application/json" \
    -d @"$file" | jq -r '.id'
}

DB_ID=$(create_named connections ./payloads/connection-db.json postgres-connection)
require_id postgres-connection "$DB_ID"
KAFKA_ID=$(create_named connections ./payloads/connection-kafka.json kafka-connection)
require_id kafka-connection "$KAFKA_ID"

SOURCE_FILE=$(mktemp)
DEST_FILE=$(mktemp)
PIPELINE_FILE=$(mktemp)
trap 'rm -f "$SOURCE_FILE" "$DEST_FILE" "$PIPELINE_FILE"' EXIT

jq --argjson id "$DB_ID" '.connection.id = $id' ./payloads/source.json >"$SOURCE_FILE"
jq --argjson id "$KAFKA_ID" '.connection.id = $id' ./payloads/destination.json >"$DEST_FILE"

SOURCE_ID=$(create_named sources "$SOURCE_FILE" test-source)
require_id test-source "$SOURCE_ID"
DEST_ID=$(create_named destinations "$DEST_FILE" test-destination)
require_id test-destination "$DEST_ID"

PIPELINE_ID=$(id_by_name pipelines "$PIPELINE")
if [[ -z "$PIPELINE_ID" ]]; then
  echo "Creating pipeline ${PIPELINE}"
  jq --argjson source "$SOURCE_ID" --argjson destination "$DEST_ID" \
    '.source.id = $source | .destination.id = $destination' ./payloads/pipeline.json >"$PIPELINE_FILE"
  PIPELINE_ID=$(curl -sf -X POST "${HOST}/api/pipelines" \
    "${AUTH[@]}" \
    -H "Content-Type: application/json" \
    -d @"$PIPELINE_FILE" | jq -r '.id')
else
  echo "Reusing pipeline ${PIPELINE} id=${PIPELINE_ID}"
fi
require_id "$PIPELINE" "$PIPELINE_ID"

echo ">>> Waiting for the pipeline deployment..."
# The conductor only writes a DebeziumServer CR; debezium-operator turns that into a
# Deployment a few seconds later. `kubectl rollout status` errors with NotFound rather
# than waiting, so give the operator a chance to create it first.
for _ in $(seq 1 60); do
  if kubectl get "deploy/${PIPELINE}" -n "$NAMESPACE" >/dev/null 2>&1; then
    break
  fi
  sleep 2
done
kubectl rollout status "deploy/${PIPELINE}" -n "$NAMESPACE" --timeout="$TIMEOUT"

echo ">>> Pipeline is running"
echo "Open ${HOST}/ and sign in as dbz-admin / dbz-admin"
echo "Then try dbz-viewer, dbz-operator and dbz-norole to see permissions differ."
