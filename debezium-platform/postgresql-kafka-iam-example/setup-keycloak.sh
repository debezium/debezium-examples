#!/usr/bin/env bash
# Deploy Keycloak with the example realm.
#
# This runs BEFORE the platform on purpose: the conductor fetches the OIDC
# discovery document during startup, so if the issuer is unreachable it never
# finishes booting.
set -euo pipefail

cd "$(dirname "$0")"
source ./env.sh

echo ">>> Importing the realm from keycloak/debezium-realm.json..."
kubectl create configmap keycloak-realm \
  --from-file=debezium-realm.json=./keycloak/debezium-realm.json \
  -n "$NAMESPACE" --dry-run=client -o yaml | kubectl apply -f -

echo ">>> Deploying Keycloak ${KEYCLOAK_VERSION}..."
kubectl apply -n "$NAMESPACE" -f ./keycloak/keycloak.yaml

echo ">>> Waiting for Keycloak..."
kubectl rollout status deploy/keycloak -n "$NAMESPACE" --timeout="$TIMEOUT"

echo ">>> Issuer as your browser sees it:"
curl -sS "${ISSUER}/.well-known/openid-configuration" | jq -r .issuer

echo ">>> Issuer as the conductor pod will see it (must be identical):"
kubectl run issuer-check --rm -i --restart=Never --quiet \
  -n "$NAMESPACE" --image=curlimages/curl -- \
  curl -sSk "${ISSUER}/.well-known/openid-configuration" \
  | grep -o '"issuer":"[^"]*"'
# grep, not jq: `kubectl run --rm` appends `pod "..." deleted` to the output
# and that trailing text breaks a JSON parse.

echo
echo ">>> Keycloak is ready at ${ISSUER%/realms/*} (admin / admin)"
echo "Next: ./setup-platform.sh"
