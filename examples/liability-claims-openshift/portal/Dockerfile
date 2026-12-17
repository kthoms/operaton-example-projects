# Capitol portal: the Spring Boot jar of the portal module on a JRE.
#
# Build context is the example root. ARTIFACTS is where the build staged the jar (portal.jar), as for the engine:
#   ./mvnw package  && docker build -f portal/Dockerfile --build-arg ARTIFACTS=portal/target/docker .
#   ./gradlew assemble && docker build -f portal/Dockerfile --build-arg ARTIFACTS=portal/build/docker .
#
# Runtime environment: DB_URL (e.g. jdbc:postgresql://postgres:5432/capitol?currentSchema=portal), DB_USER,
# DB_PASSWORD, KEYCLOAK_URL (e.g. http://keycloak:8080; the issuer is KEYCLOAK_URL/realms/capitol and must be
# reachable by the browsers too), ENGINE_REST_URL, ENGINE_USER, ENGINE_PASSWORD, PORTAL_INTERNAL_TOKEN,
# PORTAL_BASE_URL (the URL policyholders use), PORTAL_CLIENT_SECRET.
FROM docker.io/library/eclipse-temurin:21-jre

ARG ARTIFACTS

# OpenShift runs the container as an arbitrary user in group 0: the jar is readable by it, nothing is written.
COPY --chown=1001:0 ${ARTIFACTS}/portal.jar /app/portal.jar
RUN chmod g=u /app/portal.jar
USER 1001

ENV SERVER_PORT=8080
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/portal.jar"]
