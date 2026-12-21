Securing the Debezium Platform with IAM (OIDC)
===

This example walks you through running the Debezium Management Platform with **authentication and authorization enabled**, backed by a Keycloak identity provider.

It builds on [`../postgresql-kafka-example`](../postgresql-kafka-example), which provides a detailed UI walkthrough covering Connections, Sources, Destinations, and Pipelines, explaining each field along the way. If you're new to the Platform, start with that example first.

Here, we reuse the same PostgreSQL-to-Kafka setup and focus on standing up an identity provider, wiring the Platform to it, and watching the same UI behave differently for four users with different roles. For more details, see the [Platform IAM documentation](https://debezium.io/documentation/reference/operations/debezium-platform.html#debezium-platform-iam).

Each step is backed by a script that you can run as you follow along. All scripts source [`env.sh`](./env.sh) for shared configuration, including the cluster name, namespaces, chart versions, and hostnames, so you only need to update these values in one place.

How a request gets authorized
---

```mermaid
flowchart LR
    subgraph IDP["Identity provider"]
        KC["Keycloak<br/>realm: debezium"]
    end

    subgraph USER["User-facing"]
        UI(["Stage UI<br/>https://platform.debezium.io"])
    end

    COND["Conductor API<br/>/api/*"]

    UI -- "1. Authorization Code + PKCE" --> KC
    KC -- "2. access token<br/>aud=conductor<br/>realm_access.roles=[dmp-*]" --> UI
    UI -- "3. Bearer token" --> COND
    COND -- "4. fetch JWKS over HTTPS<br/>(trusts the mounted CA)" --> KC
    COND -- "5. roles -> permission bundle<br/>@PermissionsAllowed" --> DEC{"allow<br/>or 403"}

    classDef idp fill:#fff3e0,stroke:#e65100,stroke-width:1.5px
    classDef userFacing fill:#e3f2fd,stroke:#0d47a1,stroke-width:1.5px
    class KC idp
    class UI userFacing
```

The conductor never calls Keycloak to check a request. It fetches the realm's signing keys once, then validates each token offline: signature, expiry, issuer, and **audience**. The role names in the token are mapped to a permission bundle, and endpoints are gated with `@PermissionsAllowed`.

Prepare the environment
---

**Prerequisites**

- [minikube](https://minikube.sigs.k8s.io/docs/)
- `kubectl`, `helm`
- `curl`, [`jq`](https://jqlang.org/) and `python3` (used by the seed and verify scripts)
- [`mkcert`](https://github.com/FiloSottile/mkcert) — issues the locally-trusted certificate

> **_NOTE:_** This example reuses the same minikube profile name (`debezium`) and `/etc/hosts` entry
> (`platform.debezium.io`) as [`../postgresql-kafka-example`](../postgresql-kafka-example). Run `./clean-up.sh`
> in that example first if you still have it running, or edit `CLUSTER` in [`env.sh`](./env.sh) to use a
> different profile.

```sh
./create-environment.sh
```

This provisions the cluster and adds **two** `/etc/hosts` entries, one more than the other platform examples: `platform.debezium.io` and `keycloak`.

> **_NOTE:_** On macOS, keep the printed `sudo minikube tunnel -p debezium` command running in a separate
> terminal for the rest of this example — the ingress isn't reachable from the host without it. The tunnel
> needs your password to bind ports 80 and 443; if you mistype it the process keeps running while nothing
> listens, and every later `curl` fails with `code=000`. Check with `lsof -nP -iTCP:443 -sTCP:LISTEN`.

Install the platform with IAM
---

### 1. Issue a locally-trusted certificate

```sh
./setup-tls.sh
```

This runs `mkcert -install` (adding its root CA to your OS and browser trust store), issues one certificate covering both hostnames, and creates three secrets:

| Secret | Used by |
|---|---|
| `platform-tls` | the platform ingress |
| `keycloak-tls` | the Keycloak ingress, and Keycloak itself to serve HTTPS |
| `keycloak-ca` | mounted into the conductor so it trusts the issuer |

#### Why HTTPS is mandatory here

Unlike the other platform examples, this one cannot run over plain HTTP.

The browser login flow is Authorization Code with PKCE, and the PKCE code verifier is hashed with `crypto.subtle`. Browsers only expose that API on a **secure context** — HTTPS, `localhost`, or `127.0.0.1`. On `http://platform.debezium.io` the UI fails before it ever contacts Keycloak:

```
Sign-in failed
Crypto.subtle is available only in secure contexts (HTTPS).
```

Enabling `ingress.tls` also flips the scheme the chart derives for `CONDUCTOR_URL` and the conductor's CORS origin, so the UI and API agree on `https://`.

### 2. Install the source database and destination Kafka

Same as the base example: a PostgreSQL instance pre-seeded with the `inventory` schema as the source, and a Strimzi-managed Kafka cluster as the destination.

```sh
./setup-infra.sh
```

### 3. Deploy Keycloak

```sh
./setup-keycloak.sh
```

> **_NOTE:_** Keycloak must be running **before** the platform. The conductor fetches the OIDC discovery
> document during startup, so if the issuer is unreachable it never finishes booting.

The script imports [`keycloak/debezium-realm.json`](./keycloak/debezium-realm.json) and then prints the issuer twice — once as your browser resolves it and once from inside the cluster. They must be identical; see below.

#### Why the issuer is `https://keycloak`

The `iss` claim in a token is compared byte-for-byte. Your browser and the conductor pod must reach Keycloak at the **same URL**, or every token is rejected with a 401 that explains nothing.

The single-label host `keycloak` is what makes that possible:

- **browser** → `/etc/hosts` `127.0.0.1 keycloak` → `minikube tunnel` :443 → ingress → Service
- **conductor pod** → CoreDNS resolves the bare label through the namespace search domain → Service :443

A dotted name such as `keycloak.example.com` would **not** work: CoreDNS forwards it upstream, and the conductor could never reach the issuer.

`KC_HOSTNAME: https://keycloak` pins the value. Without it Keycloak derives `iss` from the `Host` header, so a pod-internal call would mint a different issuer than the browser sees.

### 4. Deploy the Debezium Platform

```sh
./setup-platform.sh
```

Here we install the same `debezium-platform` Helm chart, but [`values.yaml`](./values.yaml) adds the IAM blocks on top of the usual `domain`/`database`/`ingress` settings:

```yaml
conductor:
  security:
    enabled: true
  oidc:
    authServerUrl: https://keycloak/realms/debezium
    clientId: conductor
    audience: conductor
stage:
  oidc:
    issuer: https://keycloak/realms/debezium
    clientId: stage
```

`conductor.security.enabled` is the **single switch**. It governs both authentication (`quarkus.oidc.tenant-enabled` is derived from it inside the conductor) and authorization, so the two can never be configured to disagree.

`audience` is required. Without it Quarkus skips audience validation entirely, and a token minted for any other client in the same realm would be accepted.

#### Trusting a private CA

The conductor fetches the realm's JWKS over HTTPS, and mkcert's root CA is not in the container's trust store. The documentation's *"if the identity provider uses a private CA, configure a truststore for the conductor"* maps onto these chart values:

```yaml
conductor:
  extraVolumes:
    - name: oidc-ca
      secret:
        secretName: keycloak-ca
  extraVolumeMounts:
    - name: oidc-ca
      mountPath: /etc/conductor/oidc-ca
      readOnly: true

env:
  - name: QUARKUS_TLS_KEYCLOAK_TRUST_STORE_PEM_CERTS
    value: /etc/conductor/oidc-ca/ca.pem
  - name: QUARKUS_OIDC_TLS_TLS_CONFIGURATION_NAME
    value: keycloak
```

The mount provides the PEM; the two environment variables register it as a named TLS configuration in Quarkus' TLS registry and tell the OIDC client to use it. With a publicly-trusted certificate none of this is needed.

> **_NOTE:_** Do not disable TLS verification instead. It is tempting in a local example and a liability
> everywhere else.

The script asserts two things before it exits: that the conductor logged `IAM is ENABLED`, and that an unauthenticated API call returns `401`.

```sh
$ kubectl logs deploy/conductor -n debezium-platform | grep "IAM is"

IAM is ENABLED. Issuer=https://keycloak/realms/debezium, 4 role mapping(s) (shipped defaults), 18 permissions in the catalogue.
```

> **_NOTE:_** The conductor also warns that `conductor.security.internal-credential.secret` is unset. That is
> expected here. Debezium Server's snapshot-notification callbacks cannot present an OIDC token, so they fall
> back to the proxy-provenance check on `/api/internal/*`. Snapshots still work.

### 5. Verify the realm

```sh
./verify-realm.sh
```

31 assertions covering the realm flags, all four roles, both clients, PKCE, redirect URIs, CORS origins, the audience mapper, every user and their roles, and live tokens — including that `iss` matches what the Helm values configured. Each failure names the Keycloak console screen that fixes it.

Exit code `0` means everything the platform depends on is in place.

### 6. Seed the pipeline

```sh
./seed-pipeline.sh
```

Same pipeline as the base example, with one difference: every call carries a bearer token. The script signs in to Keycloak as `dbz-admin` and fails early with a clear message if the token is missing the `conductor` audience.

What the realm contains
---

### Roles

Role names are matched **byte-for-byte** against the conductor's shipped bundles. A typo grants nothing, silently.

| Realm role | Permissions |
|---|---|
| `dmp-admin` | Every permission in the catalogue |
| `dmp-editor` | All reads plus writes, short of vaults and alert channels |
| `dmp-operator` | Restart a pipeline, trigger a snapshot, read logs. No configuration changes, no vault access |
| `dmp-viewer` | Observe only. Every `:read` except `vault:read` |

These are the defaults that apply when `conductor.security.roleMappings` is empty. To map your own directory's group names instead:

```yaml
conductor:
  security:
    roleMappings:
      - role: platform-engineering
        permissions: ["*"]
      - role: sre-oncall
        permissions: [pipeline:read, pipeline:operate, pipeline:logs]
```

### Clients

| Client | Purpose |
|---|---|
| `stage` | Public client used by the browser. Authorization Code + PKCE (`S256`). Mints the tokens |
| `conductor` | Exists only so `aud` has something to point at. Every login flow is disabled |

The **audience mapper lives on `stage`, not on `conductor`** — the audience is stamped in by whoever mints the token. Keycloak only adds a client to `aud` when a mapper says so, and missing it is the single most common reason a correct-looking setup returns 401 on every call.

### Users

Password equals the username for all of them.

| User | Role | What you should see |
|---|---|---|
| `dbz-admin` | `dmp-admin` | Everything |
| `dbz-editor` | `dmp-editor` | Can edit pipelines; no vault or alert-channel writes |
| `dbz-operator` | `dmp-operator` | Can restart and snapshot; edit actions are unavailable |
| `dbz-viewer` | `dmp-viewer` | Read-only |
| `dbz-norole` | *none* | The "no access" screen |

`dbz-norole` is worth signing in as at least once: it is the only check that the platform denies an authenticated-but-unauthorized user rather than falling open.

Try it in the UI
---

Open <https://platform.debezium.io/> and sign in as `dbz-admin`.

Then sign out and sign in as `dbz-viewer`. The same pipeline is visible, but the actions that would change it are gone — the UI reads the caller's permissions from `GET /api/me`, never from the token, so what you see always matches what the conductor would actually allow.

Finally, try `dbz-norole` to see the access-denied screen.

You can inspect the realm at <https://keycloak/> with `admin` / `admin`.

> **_NOTE:_** Keycloak runs with `start-dev`, which keeps its state in memory. Changes made in the admin
> console are lost when the pod restarts. To make a change stick, edit
> [`keycloak/debezium-realm.json`](./keycloak/debezium-realm.json) and re-run `./setup-keycloak.sh`, then
> `kubectl rollout restart deploy/keycloak -n debezium-platform`.

Troubleshooting
---

| Symptom | Cause |
|---|---|
| `Crypto.subtle is available only in secure contexts` | The UI is being served over HTTP. `ingress.tls` must be enabled |
| Every API call returns 401, the realm looks correct | Audience mapper missing or on the wrong client. Run `./verify-realm.sh` |
| Conductor pod will not start, `IAM configuration is invalid` | The startup validator refuses partial enforcement; the reason is printed |
| Conductor cannot reach the issuer / PKIX path building failed | The `keycloak-ca` mount or the two `QUARKUS_*` variables are missing |
| Log says `IAM is DISABLED` | `conductor.security.enabled` did not reach the chart |
| Browser warns the certificate is untrusted | `mkcert -install` did not run, or the browser needs a restart |
| Everything returns `code=000` | `minikube tunnel` is not bound. Check `lsof -nP -iTCP:443 -sTCP:LISTEN` |
| `invalid redirect_uri` on the Keycloak page | The origin is not registered on the `stage` client |

Clean up
---

```sh
./clean-up.sh
```

Deletes the minikube profile and prints the commands to remove the `/etc/hosts` entries and the mkcert root CA.
