CLUSTER=debezium
NAMESPACE=debezium-platform
DEBEZIUM_PLATFORM_DOMAIN=platform.debezium.io
# Single-label host on purpose: it must resolve to the same Keycloak from your
# browser AND from inside the conductor pod. See "Why the issuer is https://keycloak"
# in the README.
KEYCLOAK_DOMAIN=keycloak
DEBEZIUM_PLATFORM_CHART_VERSION=3.8.0
STRIMZI_VERSION=0.45.1
KEYCLOAK_VERSION=26.8.2
REALM=debezium
PIPELINE=test-pipeline
HOST=https://platform.debezium.io
ISSUER=https://keycloak/realms/debezium
# Password equals the username for every user in keycloak/debezium-realm.json.
SEED_USER=dbz-admin
TIMEOUT=600s
