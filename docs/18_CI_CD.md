# 18 — Build, test and release workflows

## 1. Continuous integration

The [CI workflow](../.github/workflows/ci.yml) targets pushes and pull requests to main. It ignores changes confined to Markdown, documentation, the website and its deployment workflow. Java jobs use JDK 21 and installed Maven. Docker is required for the container-based tests.

| Job | What it runs |
|---|---|
| build-unit | Maven verification with integration tests skipped and Spotless checks |
| integration | After build-unit, the integration profile with `TC_REDIS_IMAGE` set to Redis 6.2, 7 and 8 in separate jobs |
| cluster | A disposable cluster with three primaries and three replicas, followed by the selected RedisClusterVerification suite and cleanup |

From the repository root, reproduce the first two checks with the following commands. Change the Redis image tag to select another matrix entry.

```bash
mvn -B verify spotless:check -DskipITs
TC_REDIS_IMAGE=redis:7 mvn -B verify -Pintegration
```

For cluster checks, follow the setup and cleanup steps in the workflow. Use a disposable cluster because tests flush scripts and exercise promotion. Keep long-running tests isolated from other builds. A Maven clean deletes the scratch directory under `bench/target`.

## 2. Additional checks

The [consumer project](../integration-tests/consumer/README.md) has its own POM. Run `mvn -f integration-tests/consumer/pom.xml verify` for the pinned release. For local candidates install the matching BOM and modules and override `trafficcontrol.version`. Use the [verification harness](../bench/verification/README.md) for load, endurance and network faults.

The Java 25 and 27 results in the [verification report](28_VERIFICATION.md) are separate compatibility runs. The current CI workflow does not enforce the proposed coverage, mutation, ArchUnit, vulnerability or performance thresholds. See the [acceptance criteria](15_ACCEPTANCE_CRITERIA.md) for project goals.

## 3. Documentation

The [documentation workflow](../.github/workflows/docs.yml) builds the Astro site for website or workflow changes on main, or by manual dispatch. It publishes to GitHub Pages. Changes under `docs/` alone do not rebuild the site. Use Node.js 22.23.4 or newer and npm 9.6.5 or newer. Validate website changes locally with `npm --prefix website ci` and `npm --prefix website run build`.

## 4. Release

The reactor and independent BOM target `1.0.1`. To check this checkout on a Java 21 Linux host with Docker, run the following from the repository root.

```bash
mvn -B -Pintegration spotless:check install
mvn -B -f integration-tests/consumer/pom.xml -Dtrafficcontrol.version=1.0.1 verify
npm --prefix website ci
npm --prefix website run build
```

The [verification report](28_VERIFICATION.md) records 1.0.1 release checks, the separate consumer run against Maven Central and earlier 1.0.0 performance results. Review [dependency advisories](../DEPENDENCY_OVERRIDES.md) before each release.

Run [Verify release candidate](../.github/workflows/release-checks.yml) manually to rehearse a version such as `1.0.1` without publishing. Linux runs Spotless and the integration suite, installs the versioned reactor locally and verifies the standalone consumer against that BOM. Windows builds the same version and runs the PowerShell showcase on port 18080. Neither job receives publishing credentials.

The [release workflow](../.github/workflows/release.yml) runs those checks before submitting a signed bundle. Pushing a version tag such as `v1.0.1` or dispatching **Publish to Maven Central** starts this submission. The release profile excludes bench and demo. The standalone consumer is outside the reactor. The default is `autoPublish=false`. Review and publish validated deployments in the Central Portal separately. For [1.0.1](https://github.com/ezManish/spring-boot-rate-limiting-framework/actions/runs/52584810073), the deployment ID in the upload log identified the validated bundle for manual publication. The [one-time 1.0.0 workflow](https://github.com/ezManish/spring-boot-rate-limiting-framework/actions/runs/52527553995) uses the original tag after verifying library source equality. Only that release is configured for automatic publication after validation.

Keep installation examples on the available release until the new artifacts resolve from Central. Then update the README, quickstarts, site examples, release notes, [support table](../SECURITY.md), site security page and consumer default together. Replace the candidate heading with the published version and date and update its incoming links. Verify the consumer with a fresh Maven repository.

For tag releases, the workflow attaches CycloneDX JSON files to the GitHub release. Check the [dependency policy](22_REPOSITORY_AND_DEPENDENCY_POLICY.md), [override register](../DEPENDENCY_OVERRIDES.md) and [changelog](../CHANGELOG.md) before releasing. Keep publishing and signing credentials in the configured secret store.
