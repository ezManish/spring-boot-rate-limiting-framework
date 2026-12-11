# Runtime dependency overrides

The parent (`trafficcontrol-parent`) aligns Tomcat embed core, EL, WebSocket and Jasper at 10.1.63 for repository builds and the `demo` module. Spring Boot 3.5.16 manages 10.1.55. Consumers using `spring-boot-starter-parent` govern runtime patch versions via their own BOM unless they explicitly override them. [Apache Tomcat security advisories](https://tomcat.apache.org/security-10.html)

The parent imports the Jackson 2.23.0, Netty 4.1.142.Final and Log4j 2.26.1 BOMs ahead of Boot for repository builds and tests.

Spring Framework 6.2.19 is the newest public 6.2 patch found on Maven Central. OSV lists affected code in MVC server-sent event fragment rendering, XsltView and EscapedErrors. Applications using those features need a vendor-supported patched build or migration to a supported framework line. [Spring Framework advisories](https://spring.io/security)
