#!/usr/bin/env bash
#
# Verifies that the debezium realm is configured the way the conductor and the
# stage UI need it. Works against any Keycloak:
#
#   ./verify-realm.sh                    # defaults to https://keycloak
#   ./verify-realm.sh https://keycloak
#
# Exists because the cheap checks (does the issuer resolve? does one token
# work?) pass even when the realm import was partial. This asserts every piece
# the platform actually depends on, and names the console screen to fix.
#
# Env overrides: ADMIN_USER, ADMIN_PASS, ORIGIN

set -uo pipefail

BASE=${1:-https://keycloak}
REALM=${2:-debezium}
ADMIN_USER=${ADMIN_USER:-admin}
ADMIN_PASS=${ADMIN_PASS:-admin}
ORIGIN=${ORIGIN:-https://platform.debezium.io}

fails=0
pass() { printf '  \033[32mPASS\033[0m  %s\n' "$1"; }
fail() { printf '  \033[31mFAIL\033[0m  %s\n' "$1"; fails=$((fails + 1)); }
note() { printf '        %s\n' "$1"; }
head() { printf '\n\033[1m%s\033[0m\n' "$1"; }

jwt_claims() {
  # stdin: a JWT. stdout: its payload as JSON.
  cut -d. -f2 | python3 -c '
import base64, json, sys
p = sys.stdin.read().strip()
sys.stdout.write(json.dumps(json.loads(base64.urlsafe_b64decode(p + "=" * (-len(p) % 4)))))
'
}

echo "Verifying realm '${REALM}' at ${BASE}"

# ─── Admin token ─────────────────────────────────────────────────────────────
head "Admin access"
TOKEN=$(curl -sS -m 10 -X POST "${BASE}/realms/master/protocol/openid-connect/token" \
  -d grant_type=password -d client_id=admin-cli \
  --data-urlencode "username=${ADMIN_USER}" \
  --data-urlencode "password=${ADMIN_PASS}" 2>/dev/null | jq -r '.access_token // empty')

if [ -z "$TOKEN" ]; then
  fail "cannot obtain an admin token from ${BASE}/realms/master"
  note "Is Keycloak up, and are ADMIN_USER/ADMIN_PASS right?"
  exit 1
fi
pass "admin token acquired"

api() { curl -sS -m 10 -H "Authorization: Bearer ${TOKEN}" "${BASE}/admin/realms/${REALM}$1"; }

# ─── Realm ───────────────────────────────────────────────────────────────────
head "Realm"
realm_json=$(api "")
if [ "$(printf '%s' "$realm_json" | jq -r '.realm // empty')" != "$REALM" ]; then
  fail "realm '${REALM}' not found"
  exit 1
fi
pass "realm '${REALM}' exists"

[ "$(printf '%s' "$realm_json" | jq -r .enabled)" = "true" ] \
  && pass "realm is enabled" || fail "realm is disabled"

ssl=$(printf '%s' "$realm_json" | jq -r .sslRequired)
if [ "$ssl" = "external" ] || [ "$ssl" = "all" ]; then
  pass "sslRequired=${ssl} (this example is served over HTTPS)"
else
  fail "sslRequired=${ssl}, expected external"
  note "Realm settings -> General -> Require SSL -> External requests"
fi

# ─── Realm roles ─────────────────────────────────────────────────────────────
head "Realm roles"
roles=$(api /roles | jq -r '.[].name')
for r in dmp-admin dmp-editor dmp-operator dmp-viewer; do
  if printf '%s\n' "$roles" | grep -qx "$r"; then
    pass "realm role ${r}"
  else
    fail "realm role ${r} is missing"
    note "Realm roles -> Create role. Must be a REALM role, not a client role."
  fi
done

# ─── conductor client ────────────────────────────────────────────────────────
head "Client: conductor (audience target)"
conductor=$(api "/clients?clientId=conductor" | jq -r '.[0] // empty')
if [ -z "$conductor" ]; then
  fail "client 'conductor' does not exist"
  note "The audience mapper cannot point at a client that is not registered."
else
  pass "client 'conductor' exists"
  if [ "$(printf '%s' "$conductor" | jq -r .standardFlowEnabled)" = "false" ] \
     && [ "$(printf '%s' "$conductor" | jq -r .directAccessGrantsEnabled)" = "false" ]; then
    pass "all login flows disabled (it only names an audience)"
  else
    note "INFO: a login flow is enabled on 'conductor'. Harmless, but it never needs one."
  fi
fi

# ─── stage client ────────────────────────────────────────────────────────────
head "Client: stage (browser, PKCE)"
stage=$(api "/clients?clientId=stage" | jq -r '.[0] // empty')
if [ -z "$stage" ]; then
  fail "client 'stage' does not exist"
  exit 1
fi
pass "client 'stage' exists"

check_stage() { # field expected label hint
  local got
  got=$(printf '%s' "$stage" | jq -r "$1")
  if [ "$got" = "$2" ]; then pass "$3"; else fail "$3 (got: ${got})"; note "$4"; fi
}

check_stage '.publicClient' 'true' 'is a public client' \
  'Clients -> stage -> Settings -> Client authentication must be Off.'
check_stage '.standardFlowEnabled' 'true' 'standard flow enabled' \
  'Clients -> stage -> Settings -> Capability config.'
check_stage '.directAccessGrantsEnabled' 'true' 'direct access grants enabled' \
  'Needed by seed-iam.sh and these checks. Capability config.'
check_stage '.attributes["pkce.code.challenge.method"]' 'S256' 'PKCE method is S256' \
  'Clients -> stage -> Advanced tab -> Advanced settings.'
check_stage ".redirectUris | index(\"${ORIGIN}/callback\") != null" 'true' \
  "redirect URI ${ORIGIN}/callback registered" \
  'Clients -> stage -> Settings -> Valid redirect URIs. Must match exactly.'
check_stage ".webOrigins | index(\"${ORIGIN}\") != null" 'true' \
  "web origin ${ORIGIN} allowed (CORS)" \
  'Clients -> stage -> Settings -> Web origins. Token requests are cross-origin.'
check_stage ".attributes[\"post.logout.redirect.uris\"] | tostring | contains(\"${ORIGIN}\")" 'true' \
  "post-logout redirect ${ORIGIN} registered" \
  'Clients -> stage -> Settings -> Valid post logout redirect URIs.'

if printf '%s' "$stage" | jq -e '.redirectUris[] | select(. == "*" or . == "/*")' >/dev/null 2>&1; then
  fail "stage has a wildcard redirect URI"
  note "A wildcard redirect on a public client is a token-theft hole. Use the exact URI."
fi

# ─── Audience mapper ─────────────────────────────────────────────────────────
head "Audience mapper (the one everyone forgets)"
sid=$(printf '%s' "$stage" | jq -r .id)
mapper=$(api "/clients/${sid}/protocol-mappers/models" \
  | jq -r '.[] | select(.protocolMapper == "oidc-audience-mapper") // empty')

if [ -z "$mapper" ]; then
  fail "no audience mapper on the 'stage' client"
  note "Clients -> stage -> Client scopes -> stage-dedicated -> Add mapper -> By configuration -> Audience"
  note "It belongs on 'stage' (which mints tokens), NOT on 'conductor'."
else
  pass "audience mapper present on stage-dedicated"
  [ "$(printf '%s' "$mapper" | jq -r '.config["included.client.audience"]')" = "conductor" ] \
    && pass "targets 'conductor'" \
    || fail "targets '$(printf '%s' "$mapper" | jq -r '.config["included.client.audience"]')', expected 'conductor'"
  [ "$(printf '%s' "$mapper" | jq -r '.config["access.token.claim"]')" = "true" ] \
    && pass "added to the access token" \
    || fail "not added to the access token (the conductor validates that one)"
fi

# ─── Users ───────────────────────────────────────────────────────────────────
head "Users and role assignments"
expect_role() {
  local user=$1 want=$2
  local uid got
  uid=$(api "/users?username=${user}&exact=true" | jq -r '.[0].id // empty')
  if [ -z "$uid" ]; then
    fail "user ${user} does not exist"; return
  fi

  if [ "$(api "/users/${uid}/credentials" | jq -r '[.[].type] | index("password") != null')" != "true" ]; then
    fail "${user} has no password set"
    note "Users -> ${user} -> Credentials -> Set password, Temporary=Off"
  fi

  local req
  req=$(api "/users/${uid}" | jq -r '.requiredActions | join(",")')
  if [ -n "$req" ]; then
    fail "${user} has required actions [${req}]"
    note "These break the password grant with 'Account is not fully set up'."
  fi

  got=$(api "/users/${uid}/role-mappings/realm" \
    | jq -r '[.[].name | select(startswith("dmp-"))] | sort | join(",")')
  if [ "$got" = "$want" ]; then
    pass "${user} -> [${want:-none}]"
  else
    fail "${user} -> [${got:-none}], expected [${want:-none}]"
    note "Users -> ${user} -> Role mapping -> Assign role -> filter by REALM roles"
  fi
}

expect_role dbz-admin    dmp-admin
expect_role dbz-editor   dmp-editor
expect_role dbz-operator dmp-operator
expect_role dbz-viewer   dmp-viewer
expect_role dbz-norole   ""

# ─── End-to-end token ────────────────────────────────────────────────────────
head "End-to-end token contents"
for pair in "dbz-admin:dmp-admin" "dbz-viewer:dmp-viewer" "dbz-norole:"; do
  user=${pair%%:*}; want=${pair#*:}
  at=$(curl -sS -m 10 -X POST "${BASE}/realms/${REALM}/protocol/openid-connect/token" \
    -d grant_type=password -d client_id=stage \
    --data-urlencode "username=${user}" --data-urlencode "password=${user}" \
    | jq -r '.access_token // empty')

  if [ -z "$at" ]; then
    fail "${user}: could not obtain a token"
    note "Password must equal the username, and direct access grants must be on."
    continue
  fi

  claims=$(printf '%s' "$at" | jwt_claims)
  aud=$(printf '%s' "$claims" | jq -r '[.aud] | flatten | join(",")')
  got=$(printf '%s' "$claims" | jq -r '[.realm_access.roles[]? | select(startswith("dmp-"))] | sort | join(",")')
  iss=$(printf '%s' "$claims" | jq -r .iss)

  if printf '%s' "$aud" | tr ',' '\n' | grep -qx conductor; then
    pass "${user}: aud contains 'conductor'"
  else
    fail "${user}: aud=[${aud}], missing 'conductor'"
    note "Every API call would 401. Fix the audience mapper above."
  fi

  [ "$got" = "$want" ] && pass "${user}: roles [${got:-none}]" \
                       || fail "${user}: roles [${got:-none}], expected [${want:-none}]"

  # The claim the conductor is strictest about. It must equal OIDC_ISSUER in the
  # Helm values exactly; Keycloak derives it from KC_HOSTNAME, so a drift here
  # means every token is rejected no matter how correct the rest of the realm is.
  if [ "$iss" = "${BASE}/realms/${REALM}" ]; then
    pass "${user}: iss=${iss}"
  else
    fail "${user}: iss=${iss}, expected ${BASE}/realms/${REALM}"
    note "Set KC_HOSTNAME on the Keycloak deployment to pin this."
  fi
done

# ─── Result ──────────────────────────────────────────────────────────────────
head "Result"
if [ "$fails" -eq 0 ]; then
  printf '  \033[32mAll checks passed.\033[0m\n\n'
  exit 0
fi
printf '  \033[31m%d check(s) failed.\033[0m\n\n' "$fails"
exit 1
