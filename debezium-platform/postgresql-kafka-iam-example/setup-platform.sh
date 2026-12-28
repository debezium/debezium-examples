#!/usr/bin/env bash
# Install Debezium Platform with IAM enabled, using the values in values.yaml.
set -euo pipefail

cd "$(dirname "$0")"
source ./env.sh

echo ">>> Installing debezium-platform ${DEBEZIUM_PLATFORM_CHART_VERSION}..."
helm repo add debezium https://charts.debezium.io
helm repo update debezium

helm upgrade --install debezium-platform debezium/debezium-platform \
  --version "$DEBEZIUM_PLATFORM_CHART_VERSION" \
  --namespace "$NAMESPACE" \
  --create-namespace \
  -f ./values.yaml

echo ">>> Waiting for conductor and stage..."
kubectl rollout status deploy/conductor -n "$NAMESPACE" --timeout="$TIMEOUT"
kubectl rollout status deploy/stage -n "$NAMESPACE" --timeout="$TIMEOUT"

# The conductor refuses to boot in a partially-enforced state, so reaching this
# line at all means authentication and authorization agree. Print the proof.
echo ">>> Enforcement status reported at startup:"
kubectl logs deploy/conductor -n "$NAMESPACE" | grep -i "IAM is" || {
  echo "Could not find the IAM status line in the conductor log." >&2
  exit 1
}

echo ">>> An unauthenticated API call must be rejected:"
code=$(curl -s -o /dev/null -w "%{http_code}" "${HOST}/api/sources")
echo "GET ${HOST}/api/sources -> ${code}"
if [[ "$code" != "401" ]]; then
  echo "Expected 401. IAM is not actually enforcing." >&2
  exit 1
fi

echo
echo ">>> Platform is ready at ${HOST}/"
echo "Next: ./verify-realm.sh https://keycloak   then   ./seed-pipeline.sh"
