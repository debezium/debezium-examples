#!/usr/bin/env bash
# Issue a locally-trusted certificate for both hostnames and load it into the
# cluster as the three secrets the rest of the example expects.
#
# Why this example needs TLS at all: the browser only exposes crypto.subtle --
# which the PKCE login flow uses to hash its code verifier -- on a secure
# origin. Over plain HTTP the UI fails with "Crypto.subtle is available only in
# secure contexts (HTTPS)" before it ever reaches Keycloak.
#
# mkcert is used because its root CA is installed into your OS/browser trust
# store, so the browser accepts the certificate with no warnings and no flags.
set -euo pipefail

cd "$(dirname "$0")"
source ./env.sh

if ! command -v mkcert >/dev/null 2>&1; then
  cat >&2 <<'EOF'
mkcert is required.

  macOS:  brew install mkcert nss
  Linux:  see https://github.com/FiloSottile/mkcert#installation

Then run `mkcert -install` once to add its root CA to your trust store.
EOF
  exit 1
fi

echo ">>> Installing the mkcert root CA (no-op if already trusted)..."
mkcert -install

CERT_DIR=$(mktemp -d)
trap 'rm -rf "$CERT_DIR"' EXIT

echo ">>> Issuing a certificate for ${DEBEZIUM_PLATFORM_DOMAIN} and ${KEYCLOAK_DOMAIN}..."
mkcert -cert-file "${CERT_DIR}/tls.crt" -key-file "${CERT_DIR}/tls.key" \
  "$DEBEZIUM_PLATFORM_DOMAIN" "$KEYCLOAK_DOMAIN"

echo ">>> Creating namespace ${NAMESPACE}"
kubectl create ns "$NAMESPACE" --dry-run=client -o yaml | kubectl apply -f -

# One certificate, two TLS secrets: the platform ingress and the Keycloak
# ingress each reference their own secret name, and Keycloak also mounts the
# keycloak-tls one to serve HTTPS itself.
for name in platform-tls keycloak-tls; do
  echo ">>> Creating secret ${name}"
  kubectl create secret tls "$name" \
    --cert="${CERT_DIR}/tls.crt" --key="${CERT_DIR}/tls.key" \
    -n "$NAMESPACE" --dry-run=client -o yaml | kubectl apply -f -
done

# The conductor fetches the issuer's JWKS over HTTPS and must trust the signer.
# mkcert's root CA is not in the container's trust store, so it is mounted in
# and selected through Quarkus' TLS registry (see values.yaml).
CA_ROOT="$(mkcert -CAROOT)/rootCA.pem"
if [[ ! -f "$CA_ROOT" ]]; then
  echo "Could not find the mkcert root CA at ${CA_ROOT}" >&2
  exit 1
fi

echo ">>> Creating secret keycloak-ca from ${CA_ROOT}"
kubectl create secret generic keycloak-ca \
  --from-file=ca.pem="$CA_ROOT" \
  -n "$NAMESPACE" --dry-run=client -o yaml | kubectl apply -f -

echo ">>> TLS is ready"
echo "Next: ./setup-infra.sh"
