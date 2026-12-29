# 13 — Security boundaries

These controls describe the current workspace build. Compare the [upgrade notes](../CHANGELOG.md#100-candidate) with the version deployed in your service.

## 1. Client identity

- Resolve USER from the authenticated principal. JWT and tenant claim keys depend on verified claims. Populate `claim.*` and `jwt.*` request attributes only from trusted server-side code.
- Leave `trafficcontrol.trusted-proxies` empty for direct clients. When using a gateway, list only the networks that actually proxy the service. Strip caller-supplied forwarding headers at the edge. Avoid rewriting the remote address before the limiter runs.
- Configure tenant headers only when a trusted upstream sets them. An API key header used for rate limiting does not authenticate the caller.
- Choose `on-missing-key` deliberately. FALLBACK_IP shares a quota behind NAT. ANONYMOUS shares one quota for unidentified callers. SKIP bypasses admission. REJECT returns an identity-required problem.

Each policy resolves one key. A composite identity limits each combination of its parts. Multiple rules under that policy do not create independent per-account and per-IP buckets. For login protection, combine edge IP limits with an appropriate authenticated application policy. Choose fail-closed behavior where admission must stop during a store outage.

## 2. Administration

Keep the admin API disabled unless operators need live edits. Require authentication and the configured role for the base path, all subpaths and all methods. Startup validation checks representative paths. Verify the effective authorization rules with requests from anonymous, ordinary and privileged users. Protect management endpoints separately.

Use ETags for concurrent writers. Restrict access to audit data, which can contain actors and policy values. Checksums help compare content. They do not authenticate writers or make history tamper-evident. See the [admin API](05_API_SPECIFICATION.md#5-admin-api).

## 3. Redis

Isolate Redis on a private network and use authenticated connections. Use TLS with certificate verification and scope ACLs to the deployment's keys, channels and required operations. A namespace separates application data but grants no access control.

Test the service account against the actual [Lua scripts](../store-redis/src/main/resources/lua/) and [policy synchronization code](../spring-boot-starter/src/main/java/io/github/ezmanish/trafficcontrol/spring/web/policy/update/). Include startup, script loading after cache loss, expiry maintenance, lease renewal and release, and enabled configuration operations. Test Cluster discovery separately. The exact permissions depend on deployed features.

## 4. Disclosure and availability

Keep problem detail and instance exposure disabled on public endpoints unless needed. Avoid raw identifiers in application logs and metric tags. The starter hashes identity keys. Direct store callers supply their own key material. Treat stable hashes as linkable identifiers.

Monitor key cardinality, memory and rejected writes. Eviction can reset quotas before expiry. A network fault, fail-open policy or delayed replication can also change enforcement. See the [runbook](23_OPERATIONS_RUNBOOK.md).

## 5. Verification and reporting

Review [security test cases](09_TEST_CASES.md), [QA findings](29_PROJECT_AUDIT.md), [dependency overrides](../DEPENDENCY_OVERRIDES.md) and [actual CI checks](18_CI_CD.md). Reassess dependency findings against the intended release. Follow the [security reporting policy](../SECURITY.md) for disclosures.
