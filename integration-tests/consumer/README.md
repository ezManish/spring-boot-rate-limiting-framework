# Standalone consumer integration tests

This Spring Boot application imports the TrafficControl BOM and resolves the starter, metrics and Redis modules through Maven. It has its own POM outside the root reactor. Use [demo](../../demo/) for a runnable example built directly with workspace modules.

## Run the tests

Use Java 21 and Maven 3.9 from the repository root. The default dependency version is `0.1.0`. Maven uses its local cache and configured repositories. Use a fresh Maven repository if you need to verify publication independently of locally installed artifacts.

```bash
mvn -f integration-tests/consumer/pom.xml verify
```

To test workspace changes, first install the matching modules and BOM locally. Keep the version override aligned with the root POM.

```bash
mvn install
mvn -f integration-tests/consumer/pom.xml -Dtrafficcontrol.version=1.0.0 verify
```

The consumer pins Tomcat 10.1.63, Jackson 2.23.0, Netty 4.1.142.Final and Log4j 2.26.1 in its own POM. Applications importing the TrafficControl BOM manage their own runtime dependencies. See the [dependency review](../../DEPENDENCY_OVERRIDES.md).

The suite exercises HTTP admission, identity resolution, policy updates, servlet context paths, concurrency and metrics. Run it separately from sustained performance measurements.

## Try the HTTP endpoints

Run either launcher from the repository root with port 8090 available. Both start a temporary application, send requests to orders, search, login and public endpoints, show rate-limit headers and check Actuator health. These are interactive demonstrations. Run Maven verification for assertions.

```bash
bash integration-tests/consumer/run-consumer.sh
```

```powershell
.\integration-tests\consumer\run-consumer.ps1
```

The Bash runner requires curl and supports `SERVER_PORT` and `TRAFFICCONTROL_VERSION`. Both launchers default to local storage. For Redis, use a disposable instance and set `TRAFFICCONTROL_STORE=redis`, `REDIS_URL` and a unique `REDIS_NAMESPACE`. The default namespace is now `consumer`. Applications that need to share counters must use the same namespace.
