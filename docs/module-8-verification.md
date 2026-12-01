# Module 8: OAuth and API security

This feature is stacked on `feature/module-7-monitoring` (PR #7). The new PR targets that branch; PR #7 remains open and unmerged. Scope is mandatory API security only.

## Start and obtain access

From the repository root in PowerShell 7, with Docker Desktop running:

```powershell
docker compose up --build -d --scale song-service=2
```

The Gateway is `http://localhost:8082`. Keycloak is `http://localhost:8085`; its realm is `microservices`. All five HTTP applications validate signed RS256 access tokens with issuer, expiry/not-before and audience `microservices`. Validation uses cached JWKS rather than a provider request for every API call. Eureka remains internal infrastructure.

| Identity | Local default | Purpose |
| --- | --- | --- |
| Keycloak console | `keycloak-admin` / `keycloak-local-password` | Provider administration only |
| Human ADMIN | `app-admin` / `admin-local-password` | Full application GET, POST, DELETE |
| Human USER | `app-user` / `user-local-password` | Application GET only |
| API ADMIN client | `api-admin` / `api-admin-local-secret` | API-client verification |
| API USER client | `api-user` / `api-user-local-secret` | Read-only API-client verification |
| Unassigned API client | `api-unassigned` / `api-unassigned-local-secret` | Valid JWT with no application role |

These are explicit local development defaults in `.env.example`, not deployment credentials. Keycloak runs in development mode on loopback. Configure unique credentials and HTTPS before external deployment. The normal `keycloak-data` volume persists users and signing keys. Startup import skips an existing realm: changing `.env` or the import JSON does not overwrite its users, secrets or roles. Update an existing realm through provider administration. `docker compose down` preserves data; do not remove normal volumes to apply a configuration change.

For a quick ADMIN request without printing the token:

```powershell
. ./scripts/oauth.ps1
$headers=Get-ApiAuthorizationHeader `
  -TokenUri http://localhost:8085/realms/microservices/protocol/openid-connect/token `
  -ClientId api-admin -ClientSecret api-admin-local-secret
Invoke-RestMethod http://localhost:8082/storages -Headers $headers
$body=@{storageType='STAGING';bucket='resources-staging';path='/example'} | ConvertTo-Json
$created=Invoke-RestMethod http://localhost:8082/storages -Method Post `
  -Headers $headers -ContentType application/json -Body $body
Invoke-RestMethod "http://localhost:8082/storages?id=$($created.id)" -Method Delete -Headers $headers
```

Use the USER client and its secret to verify GET 200 and POST/DELETE 403. Omit the header or send an invalid token to verify 401. Use `api-unassigned` to verify 403 for an authenticated caller without an application role. The helper caches access tokens and renews before expiry; keep headers/tokens out of exported logs and reports.

## Human login in Postman

Select **OAuth 2.0**, **Authorization Code (With PKCE)**, challenge method **SHA-256**. Set:

- Callback: `https://oauth.pstmn.io/v1/callback`
- Authorization URL: `http://localhost:8085/realms/microservices/protocol/openid-connect/auth`
- Access token URL: `http://localhost:8085/realms/microservices/protocol/openid-connect/token`
- Client ID: `microservices-postman`; no client secret; scope `openid`

Authorize in the browser as `app-admin` or `app-user`, then send the **access token** as a Bearer header. Use a fresh login/session when changing users. Password grants and implicit grants are disabled. The provider's built-in login is used; no optional application UI was added.

## Authorization behavior

| Request | No token | USER token | ADMIN token |
| --- | --- | --- | --- |
| Application GET | 401 | Allowed | Allowed |
| Application POST / DELETE | 401 | 403 | Allowed |
| Other application methods | 401 | 403 | 403 |
| GET health/health subpaths and Prometheus | Public | Public | Public |

An explicitly invalid Bearer token receives 401 even on a public operational path; the public exception permits requests without credentials.

The same rules apply at Gateway and direct Storage, Resource, Song and Processor HTTP surfaces, including development ports. Processor has no business controller. All other actuator paths remain authenticated and only the existing exposed endpoints are available. Health/Prometheus are the limited public operational exceptions needed by Compose and monitoring.

Bearer authentication is stateless: no Basic/form login, session or CSRF-cookie flow. Denials use the existing JSON shape `errorCode` / `errorMessage`; 401 carries `WWW-Authenticate: Bearer`. Malformed or unrelated realm roles never grant access. Rejected writes are checked against unchanged state.

Resource and Processor use their own confidential client-credentials accounts for downstream HTTP, with ADMIN under the required two-role model. Tokens are cached by application identity, renewed on expiry and evicted after invalid-token responses. Token acquisition uses bounded connect/read timeouts; temporary provider outages retain the existing Storage fallback and bounded HTTP/promotion retry behavior. Permanent credential errors remain terminal. A backend 401 evicts the token and retries the original call once with a fresh token; a second 401 or any 403 remains terminal. No failure falls back to anonymous requests. Background work does not depend on a caller's token or security context. Bearer tokens are not added to message bodies/headers. Trace IDs still cross both message hops.

## Issuer and local execution

Normal Compose advertises `KEYCLOAK_PUBLIC_URL` (default `http://localhost:8085`) as the issuer. Applications use that exact issuer and internal Keycloak JWKS/token URLs. If changing `KEYCLOAK_PORT`, also set the matching public URL. Native Java applications use localhost JWKS/token URLs; the Module 5/6 Local verifiers set their isolated provider values explicitly.

Disposable test stacks advertise issuer `http://keycloak:8080/realms/microservices` and use random mapped loopback transport ports. Issuer identity is deliberately different from the host token transport URL. Do not replace the issuer with the random URL or disable issuer validation. Test stacks own their provider volume and remove only their own generated project.

## Run tests

```powershell
./scripts/test.ps1 -Suite All
./scripts/verify-module-8.ps1
./scripts/verify-module-7.ps1
./scripts/verify-module-6.ps1 -Mode Docker
./scripts/verify-module-5.ps1 -Mode Docker
```

`test.ps1` accepts `Unit`, `Integration`, `Contracts`, `Component`, `E2E` or `All`, using Docker Maven / Java 17. All/E2E start a disposable Keycloak-backed stack and obtain tokens in memory; secrets/provider URI are passed through environment variables, not bearer-token Maven properties. Run selections sequentially because Maven cleans module targets.

The security runner uses a unique disposable stack and two Song replicas. It checks actual issuer tokens, role matrix, unchanged denied-write state, direct backend protection, authenticated asynchronous upload/promotion/download/deletion, concurrent roles, correlated logs and healthy monitoring. It also completes actual human authorization-code/PKCE S256 login and API actions through a headless protocol client. That helper accepts only a loopback provider and emulates browser loopback Secure-cookie handling. This is protocol/API evidence, not a visual UI test.

Evidence is written under `output/module-8/<project>/`: sanitized `results.json`, `pkce-results.json`, logs and exact downloaded bytes. Maven results remain in each module's category-specific `target/*-reports/` directories. The PDF report separately records observed counts and live assertions; a rendered report is not test execution proof. Raw tokens, codes and credentials are excluded from evidence JSON.

Earlier live scripts now obtain ADMIN tokens while retaining discovery, failure-recovery and monitoring scenarios. Their original documentation describes their behavior at the historical branch; add the OAuth header shown above to manual business requests on this branch. No native Local run is implied by Docker-mode evidence.

## References

- [Keycloak Docker quick start](https://www.keycloak.org/getting-started/getting-started-docker)
- [Keycloak hostname configuration](https://www.keycloak.org/server/hostname)
- [Keycloak import behavior](https://www.keycloak.org/server/importExport)
- [Spring Security servlet JWT resource server](https://docs.spring.io/spring-security/reference/6.5/servlet/oauth2/resource-server/jwt.html)
- [Spring Security reactive JWT resource server](https://docs.spring.io/spring-security/reference/6.5/reactive/oauth2/resource-server/jwt.html)
- [Spring Security OAuth client interceptor](https://docs.spring.io/spring-security/reference/6.5/servlet/oauth2/client/authorized-clients.html)

## Recorded verification

Executed on 30 November 2026; delivery report prepared on 1 December 2026.

| Category | Cases | Failures / errors / skipped |
| --- | ---: | --- |
| Unit | 358 | 0 / 0 / 0 |
| Integration | 32 | 0 / 0 / 0 |
| Contracts | 25 | 0 / 0 / 0 |
| Component | 3 | 0 / 0 / 0 |
| E2E | 15 | 0 / 0 / 0 |
| Total | 433 | 0 / 0 / 0 |

Live assertions passed separately: Module 8 security 23, Module 7 monitoring 22, Module 6 recovery 28, Module 5 discovery 9. Human ADMIN/USER PKCE login and actual API permissions passed. The review's transient token-provider and cached-token recovery findings were fixed and covered by failing-then-passing regressions.

Execution boundary: a concurrent focused Maven run caused one Resource target-clean conflict, so the remaining categories were resumed sequentially. The main runner's later E2E image rebuild stopped on Docker Hub DNS resolution. All 15 E2E cases passed in the Module 5 isolated verification copy; its application, configuration and test hashes match this worktree. The total uses that current XML, excluding the old eight-case E2E XML left in the main target directory. No uninterrupted successful `-Suite All` invocation or native Local run is claimed. Detailed XML paths/hashes and live project IDs are recorded in `output/module-8/test-results.json`; the isolated E2E reports are archived under `output/module-8/isolated-e2e-reports/`.
