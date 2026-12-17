# Operaton on WildFly for the Capitol claims example: PostgreSQL, Keycloak as identity provider, the ai-llm
# connector with the Capitol plugin, the process application, and the REST API as the only web application
# (HTTP Basic, checked against Keycloak).
#
# Build context is the example root. ARTIFACTS is where the build staged the jars and the WAR:
#   ./mvnw package  && docker build -f engine/Dockerfile --build-arg ARTIFACTS=engine/target/docker .
#   ./gradlew assemble && docker build -f engine/Dockerfile --build-arg ARTIFACTS=engine/build/docker .
#
# Runtime environment: DB_URL (e.g. jdbc:postgresql://postgres:5432/capitol?currentSchema=operaton), DB_USER,
# DB_PASSWORD, KEYCLOAK_URL (e.g. http://keycloak:8080), KEYCLOAK_CLIENT_SECRET (secret of the realm client
# operaton-identity-service), OLLAMA_BASE_URL, LLM_TEXT_MODEL.
FROM docker.io/operaton/wildfly:2.2.2-jdk21

ARG ARTIFACTS

# Server modules: Keycloak identity provider, ai-llm connector, Capitol plugin; the engine-plugins and
# Connect plugin modules of the distribution are replaced to see them. The Connect plugin's jar loses its version, so
# that our module.xml names it without one (nothing to edit when the distribution is bumped).
COPY --chown=operaton:0 engine/modules/ /operaton/modules/
RUN cd /operaton/modules/org/operaton/bpm/operaton-engine-plugin-connect/main \
    && mv operaton-engine-plugin-connect-*.jar operaton-engine-plugin-connect.jar
COPY --chown=operaton:0 ${ARTIFACTS}/keycloak/ /operaton/modules/org/operaton/bpm/extension/operaton-keycloak/main/
COPY --chown=operaton:0 ${ARTIFACTS}/ai-llm/ /operaton/modules/io/github/kthoms/operaton/connector/ai-llm/main/
COPY --chown=operaton:0 ${ARTIFACTS}/engine-plugin/ /operaton/modules/org/operaton/examples/liability-claims-openshift/engine-plugin/main/

# Datasource and engine plugins, written into standalone.xml now. The distribution's start
# script would otherwise rewrite the datasource from its own DB_* variables at every start.
COPY --chown=operaton:0 engine/configure.cli /tmp/configure.cli
RUN /operaton/bin/jboss-cli.sh --file=/tmp/configure.cli \
    && rm -rf /tmp/configure.cli /operaton/standalone/configuration/standalone_xml_history/current/*
ENV SKIP_DB_CONFIG=true

# Deployments: the REST API (exploded, to switch on its HTTP Basic filter) and the process application.
# Cockpit, Tasklist, Admin, the invoice example and the welcome page are removed.
RUN cd /operaton/standalone/deployments \
    && rm -rf operaton-webapp-*.war operaton-example-invoice-*.war operaton-welcome.war* \
    && mkdir engine-rest.war \
    && unzip -q operaton-engine-rest-*.war -d engine-rest.war \
    && rm operaton-engine-rest-*.war \
    && touch engine-rest.war.dodeploy
COPY --chown=operaton:0 engine/engine-rest-web.xml /operaton/standalone/deployments/engine-rest.war/WEB-INF/web.xml
COPY --chown=operaton:0 ${ARTIFACTS}/deployments/liability-claims.war /operaton/standalone/deployments/

# OpenShift runs the container as an arbitrary user in group 0: WildFly's writable directories belong to it.
USER root
RUN chgrp -R 0 /operaton/standalone && chmod -R g=u /operaton/standalone
USER operaton
