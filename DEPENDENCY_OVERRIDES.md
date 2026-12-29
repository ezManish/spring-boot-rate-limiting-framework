# Runtime dependency overrides

The parent (`trafficcontrol-parent`) aligns Tomcat embed core, EL, WebSocket and Jasper at 10.1.63 for repository builds and the `demo` module. Spring Boot 3.5.16 manages 10.1.55. Consumers using `spring-boot-starter-parent` govern runtime patch versions via their own BOM unless they explicitly override them. [Apache Tomcat security advisories](https://tomcat.apache.org/security-10.html)

The parent imports the Jackson 2.23.0, Netty 4.1.142.Final and Log4j 2.26.1 BOMs ahead of Boot for repository builds and tests.

## TrafficControl 1.0.0 review on 29 December 2026

After publication, we queried OSV for 60 distinct public third-party Maven coordinates and versions from the seven [release SBOMs](https://github.com/ezManish/spring-boot-rate-limiting-framework/releases/tag/v1.0.0). The results matched the 11 advisory IDs in the wider build review below. The two inventories have different scopes. Applications should check their own resolved dependencies.

The Java 21 build and standalone consumer resolved **113 distinct public Maven JAR coordinates and versions** after remediation. [OSV results](bench/verification/results/recheck/2026-12-29/osv.json) contain **11 distinct advisory IDs across eight artifact versions**. The same check before the final overrides found 27 IDs across 128 coordinates and versions. This review includes optional, test and benchmark dependencies. It excludes Maven plugins, the JDK, container images and external applications.

To reproduce, install the reactor, run `mvn dependency:list` in the reactor and separately with `-f integration-tests/consumer/pom.xml -Dtrafficcontrol.version=1.0.0`. Deduplicate public group, artifact and version triples, exclude local TrafficControl modules and submit the public coordinates to the [OSV batch API](https://google.github.io/osv.dev/api/post-querybatch/). Count each advisory ID once across all artifacts. The 28 December scan below used a different inventory.

### Resolved matches

| Scope | Change | Final check |
|---|---|---|
| Standalone consumer | Jackson BOM 2.21.4 → 2.23.0, Netty 4.1.135.Final → 4.1.142.Final, Log4j 2.24.3 → 2.26.1 | No OSV matches for the resolved artifacts in those families. All 25 consumer tests passed. |
| Redis tests | Manage Commons Lang 3.20.0 in the parent to replace 3.17.0 pulled through Commons Compress. [Advisory](https://github.com/advisories/GHSA-j288-q9x7-2f5v) | No Commons Lang match. All 210 reactor tests passed, including nine integration tests. |
| Documentation site | Astro 7.5.4, Starlight 0.43.4 and Sharp 0.35.6. Scope overrides for css-select 7.0.0 and css-what 8.1.0 to SVGO 4.1.0. | Clean install, zero npm audit findings and 26 pages built. Checked SVG optimization on both logos and the favicon. |

Run `npm --prefix website audit` separately. Keep the SVGO overrides until upstream accepts patched selector and DOM dependencies. Retest SVG optimization when removing them. The TrafficControl BOM continues to manage only TrafficControl modules. Applications must review their own dependency management.

### Remaining matches and deployment decisions

[ADR-025](docs/16_DECISION_LOG.md) retains Spring Boot 3.5. The public Maven Central versions available on 29 December ended at the versions in the first column. Spring lists the following fixes on those lines as enterprise releases. Use a supported, aligned patch set or migrate the platform before relying on affected functionality.

| Resolved line | Vendor patch covering these findings | Review of project usage |
|---|---|---|
| Boot 3.5.16 (1 ID) | [3.5.18](https://spring.io/security/cve-2026-59414/) | No direct use of EndpointRequest or PathRequest for authorization. Review host application matchers and test trailing slash variants, including actuator routes. |
| Framework 6.2.19 (6 IDs) | [6.2.20](https://spring.io/security/cve-2026-59282/) | The admin API takes JSON bodies and a scalar audit limit. No direct use of user-controlled property path binding, MVC event streams or fragment rendering, XSLT views, escaped field errors or reactive Jetty responses was found. Check other application endpoints separately. |
| Security 6.5.11 (2 IDs) | [6.5.13](https://spring.io/security/cve-2026-59273/) | Security is optional in the starter and test-scoped in the standalone consumer. No direct use of ELRequestMatcher or the [affected authentication comparisons](https://spring.io/security/cve-2026-59276/) was found. Check custom security chains and binding targets. |
| Reactor Core 3.7.19 (2 IDs) | [3.7.20](https://spring.io/security/cve-2026-47863/) | No references to bufferTimeout or windowTimeout in project Java sources or the Lettuce 6.6.0.RELEASE classes examined. Check downstream reactive pipelines using fair backpressure. |

These are source and dependency checks. They cannot exclude indirect use through auto-configuration, runtime extensions or downstream code. The 11 findings remain open.

## Dependency review on 28 December 2026

A [batch OSV query](https://google.github.io/osv.dev/api/post-querybatch/) covered 114 distinct public Maven coordinates and versions from the existing demo JAR and the reactor and standalone consumer Surefire classpaths. The scan combined runtime, optional and test dependencies. It returned **21 distinct advisory IDs** across ten artifact versions before the changes below. A version match alone does not establish that the application uses the affected feature. This snapshot predates the candidate rebuild.

### Initial dependency changes

- The standalone consumer now overrides `tomcat.version` to `10.1.63`, matching the demo. Its previous Boot default, `10.1.55`, matched eight advisories. See [Apache's fixes](https://tomcat.apache.org/security-10.html).
- The parent now manages `org.apache.commons:commons-compress` at `1.28.0` for the test suites. Testcontainers brought in `1.24.0`, which matched two [archive processing advisories](https://commons.apache.org/proper/commons-compress/security.html). This does not change the consumer BOM.

OSV returned no matches for the selected Tomcat core and Commons Compress versions. The 29 December Java 21 test reports confirmed Tomcat core 10.1.63 in the consumer and Commons Compress 1.28.0 in the reactor.

### Advisory index before changes

- **Tomcat** — [CVE-2026-55956](https://osv.dev/vulnerability/GHSA-5v3h-fjv2-54fg), [CVE-2026-65905](https://osv.dev/vulnerability/GHSA-9xv2-5v5q-p794), [CVE-2026-65637](https://osv.dev/vulnerability/GHSA-f525-44xv-f2qj), [CVE-2026-65182](https://osv.dev/vulnerability/GHSA-gcx9-497g-6cp6), [CVE-2026-68525](https://osv.dev/vulnerability/GHSA-h3x4-894j-xpx5), [CVE-2026-53404](https://osv.dev/vulnerability/GHSA-h792-v28v-ppgr), [CVE-2026-118028](https://osv.dev/vulnerability/GHSA-hjgg-fgrg-v37h), [CVE-2026-55276](https://osv.dev/vulnerability/GHSA-mqg3-r7h5-24x4)
- **Commons Compress** — [CVE-2024-26308](https://osv.dev/vulnerability/GHSA-4265-ccf5-phj5), [CVE-2024-25710](https://osv.dev/vulnerability/GHSA-4g9r-vxhx-9pgx)
- **Boot** — [CVE-2026-59414](https://osv.dev/vulnerability/GHSA-qrf8-rpgm-gx6r)
- **Framework** — [CVE-2026-47889](https://osv.dev/vulnerability/GHSA-53cv-4frm-9p27), [CVE-2026-59281](https://osv.dev/vulnerability/GHSA-549f-4rpc-3rw9), [CVE-2026-59282](https://osv.dev/vulnerability/GHSA-96vf-qc2m-7q49), [CVE-2026-59313](https://osv.dev/vulnerability/GHSA-cqhh-73qg-8434), [CVE-2026-47890](https://osv.dev/vulnerability/GHSA-j9f9-w8pj-32f8), [CVE-2026-47884](https://osv.dev/vulnerability/GHSA-pc63-qcmh-9cmg)
- **Security** — [CVE-2026-59273](https://osv.dev/vulnerability/GHSA-jvvm-h938-83p5), [CVE-2026-59276](https://osv.dev/vulnerability/GHSA-vj7f-9q44-g5xv)
- **Reactor** — [CVE-2026-47863](https://osv.dev/vulnerability/GHSA-5jp2-w3vg-5w3x), [CVE-2026-47857](https://osv.dev/vulnerability/GHSA-p9xf-3946-vr35)
