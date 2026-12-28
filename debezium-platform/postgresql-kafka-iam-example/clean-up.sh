#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"
source ./env.sh

echo ">>> Deleting minikube profile ${CLUSTER}"
minikube delete -p "$CLUSTER"

echo "The cluster is gone. To drop the hosts entries as well:"
echo "  sudo sed -i'' -e '/[[:space:]]${DEBEZIUM_PLATFORM_DOMAIN}\$/d' /etc/hosts"
echo "  sudo sed -i'' -e '/[[:space:]]${KEYCLOAK_DOMAIN}\$/d' /etc/hosts"
echo
echo "The mkcert root CA stays in your trust store. To remove it:"
echo "  mkcert -uninstall"
