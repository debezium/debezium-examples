#!/usr/bin/env bash
# Provision a local minikube cluster and point both hostnames at it.
#
# Two /etc/hosts entries are needed here, unlike the other platform examples:
# the platform itself, and Keycloak. Keycloak's must be the single label
# "keycloak" so that the same URL resolves from the browser and from inside
# the conductor pod -- see the README.
set -euo pipefail

cd "$(dirname "$0")"
source ./env.sh

echo ">>> Creating minikube cluster '${CLUSTER}' (ingress addon)..."
minikube start -p "$CLUSTER" --cpus=6 --memory=8192 --addons ingress

echo ">>> Waiting for the node..."
kubectl wait --for=condition=Ready nodes --all --timeout=300s

echo ">>> Waiting for the ingress controller..."
kubectl wait --for=condition=ready pod \
  -l app.kubernetes.io/component=controller \
  -n ingress-nginx --timeout=300s

if [[ "$(uname)" == "Darwin" ]]; then
  # minikube tunnel publishes the ingress on 127.0.0.1. On the Docker driver the
  # node IP from `kubectl cluster-info` is not reachable from the Mac host.
  IP="127.0.0.1"
else
  IP=$(kubectl cluster-info | sed -n 's/.*https:\/\/\([0-9.]*\).*/\1/p' | head -n 1)
fi

if [[ -z "$IP" ]]; then
  echo "Could not determine an IP for the ingress" >&2
  exit 1
fi

add_host_entry() {
  local host="$1"
  local existing
  existing=$(grep -E "[[:space:]]${host}([[:space:]]|$)" /etc/hosts || true)
  if [[ "$existing" == "${IP} ${host}" || "$existing" == "${IP}	${host}" ]]; then
    echo "Entry for ${host} already present"
    return
  fi
  if [[ -n "$existing" ]]; then
    if [[ "$(uname)" == "Darwin" ]]; then
      sudo sed -i '' "/[[:space:]]${host}\$/d" /etc/hosts
    else
      sudo sed -i "/[[:space:]]${host}\$/d" /etc/hosts
    fi
  fi
  echo "${IP} ${host}" | sudo tee -a /etc/hosts >/dev/null
  echo "Added ${IP} ${host}"
}

echo ">>> Pointing ${DEBEZIUM_PLATFORM_DOMAIN} and ${KEYCLOAK_DOMAIN} at ${IP} in /etc/hosts..."
add_host_entry "$DEBEZIUM_PLATFORM_DOMAIN"
add_host_entry "$KEYCLOAK_DOMAIN"

echo ">>> Cluster is ready"
if [[ "$(uname)" == "Darwin" ]]; then
  echo
  echo "On macOS, leave this running in another terminal before continuing:"
  echo "  sudo minikube tunnel -p ${CLUSTER}"
  echo
  echo "It needs your password to bind ports 80 and 443. If you mistype it the"
  echo "process keeps running while nothing listens, and every later curl fails"
  echo "with code=000. Verify with:  lsof -nP -iTCP:443 -sTCP:LISTEN"
fi
echo
echo "Next: ./setup-tls.sh"
