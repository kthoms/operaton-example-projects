# Capitol Java worker: the jar of the worker-java module and its runtime dependencies on a JRE.
#
# Build context is the example root. ARTIFACTS is where the build staged worker.jar and lib/, as for the engine
# and the portal:
#   ./mvnw package  && docker build -f worker-java/Dockerfile --build-arg ARTIFACTS=worker-java/target/docker .
#   ./gradlew assemble && docker build -f worker-java/Dockerfile --build-arg ARTIFACTS=worker-java/build/docker .
#
# Runtime environment: ENGINE_REST_URL, ENGINE_USER, ENGINE_PASSWORD, PORTAL_INTERNAL_URL, PORTAL_INTERNAL_TOKEN,
# SMTP_HOST, SMTP_PORT (plain SMTP without authentication), MAIL_FROM (optional).
FROM docker.io/library/eclipse-temurin:21-jre

ARG ARTIFACTS

# OpenShift runs the container as an arbitrary user in group 0: the jars are readable by it, nothing is written.
COPY --chown=1001:0 ${ARTIFACTS}/worker.jar /app/worker.jar
COPY --chown=1001:0 ${ARTIFACTS}/lib/ /app/lib/
RUN chmod -R g=u /app
USER 1001

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-cp", "/app/worker.jar:/app/lib/*", "org.operaton.examples.liabilityclaimsopenshift.worker.JavaWorker"]
