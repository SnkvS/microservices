# Module 8 Security Implementation Plan

Implement inline with failing regressions first and one independent final review.

**Goal:** Deliver the mandatory OAuth/JWT ADMIN/USER access requirements in a stacked PR without changing PR #7.
**Architecture:** Keycloak realm -> signed JWT -> Gateway and servlet resource servers; application-scoped OAuth clients for background HTTP work.
**Tech Stack:** Java 17, Boot 3.5.16, Cloud 2025.0.3, managed Spring Security, pinned Keycloak.
**Spec:** docs/specs/2026-11-30-module-8-security-design.md.

## Global constraints
- feature/module-8-security branches from exact PR #7 head; new PR targets feature/module-7-monitoring. No merge/close/update of PR #7.
- Mandatory API security only. Preserve API/event bodies, retries, trace propagation, monitoring, scaling and unrelated local files.
- No tool branding in branch, commits, changed file content or PR. No production disable-security switch, real secret commits or bearer tokens in AMQP/logs.

## Review focus
1. Direct backend access bypassing Gateway; prove role enforcement directly and through Gateway.
2. Valid signatures with wrong issuer/audience/time or malformed role claims; reject 401 or 403 without 500 or granting extra authorities.
3. Background processing without caller security context; prove service credentials, token renewal, trace preservation and both message hops.
4. Security changes hidden by tests disabling filters or broad actuator exclusions; use real decoder tests, limit public health/metrics to GET, keep legacy transport stubs test-only.
5. Rejected write changes state or leaves original APIs inaccessible; prove real Keycloak matrix, unchanged failed-write state and original E2E lifecycle.

## Task 1: Keycloak and JWT role enforcement
**Files:** security/keycloak/microservices-realm.json; compose.yaml, compose.testing.yaml, .env.example; security/SecurityConfiguration.java, RealmRoleConverter.java and SecurityErrors.java in Gateway and four business services; their pom.xml/application.properties; security tests alongside each service.
**Interfaces:** realm roles ADMIN/USER; JWT audience microservices; env JWT_ISSUER_URI, JWT_JWK_SET_URI; credentials client IDs api-admin, api-user, resource-service, resource-processor; JSON errorCode/errorMessage.
- [x] Record clean tracked base and passing baseline Unit cases.
- [x] Add real decoder/role tests and required test dependencies; run RED before implementing SecurityConfiguration.
- [x] Implement stateless method/role rules, claim conversion, safe 401/403 responses and strict decoder properties; run focused GREEN.
- [x] Configure realm import/credentials/issuer, health, volumes and disposable overlay; validate Compose and real issuer tokens.

## Task 2: Authenticated downstream and background calls
**Files:** Resource/Processor security/ServiceAuthenticationConfiguration.java; SongClientConfiguration.java and ProcessorClientConfiguration.java; test-only OAuth fixtures and affected discovery/contract/component tests.
**Interfaces:** bean serviceAuthenticationInterceptor:OAuth2ClientHttpRequestInterceptor; client registration internal; constant application principal; OAuth2AuthorizedClientManager using client credentials and service cache; HTTP timeout properties retain existing bounds.
- [x] RED tests: bearer and trace headers together, application credentials independent of caller, cache reuse, expired-token renewal, invalid-token eviction, no fallback on authentication failure.
- [x] Wire interceptor into actual load-balanced builders; implement manager/token transport; GREEN focused checks and affected legacy suites with explicit test-only token managers.

## Task 3: End-to-end security and compatibility
**Files:** scripts/test.ps1, scripts/verify-module-8.ps1, scripts/verify-module-7.ps1, scripts/verify-module-6.ps1 as needed; e2e-tests request helpers/features; compose.monitoring-testing.yaml if needed.
**Interfaces:** real token endpoint form client_credentials; bearer Authorization headers; disposable project ownership; results.json records matrix assertions and no tokens/secrets.
- [x] Adapt original E2E and live verifiers to authenticate while preserving coverage; add role scenarios and failure-state assertions.
- [x] Real Keycloak live run: 401 missing/invalid, 403 USER writes/roleless JWT, successful ADMIN Storage create/delete and USER read; directly test backend protection and wrong-audience/time/signature unit proofs.
- [x] Complete ADMIN recording upload, async metadata/promotion and USER download with original bytes and correlated trace; show monitoring remains usable.
- [x] Run all unit/integration/contract/component/E2E categories; one independent final review and necessary RED/GREEN fix pass.

## Task 4: Documentation, PDF and PR
**Files:** README.md, docs/module-8-verification.md, docs/testing-strategy.md; ignored output/module-8/* and output/pdf/module-8-security-report.pdf.
- [x] Document token acquisition (client credentials and human PKCE), roles, local credentials, startup, test commands, provider addressing, retention and exact verification evidence.
- [x] Create PDF from actual final counts/logs, render every page and verify layout/text; keep artifacts out of code commits unless requested.
- [ ] Commit/push only task changes, create and attach PR against feature/module-7-monitoring; verify PR #7 open/unmerged and unchanged.
