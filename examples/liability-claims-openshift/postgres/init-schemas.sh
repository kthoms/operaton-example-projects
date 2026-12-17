#!/usr/bin/env bash
# One database with one schema and one user per service (design spec section 6.1): operaton, keycloak, flowset,
# portal. Run once by the postgres image from /docker-entrypoint-initdb.d/ when the data directory is empty, in the
# OpenShift StatefulSet (openshift/base/postgres.yaml) and in the integration tests (CapitolStack).
#
# The passwords come from the environment (on OpenShift the Secret capitol-secrets), so they are set in one place:
# OPERATON_DB_PASSWORD, KEYCLOAK_DB_PASSWORD, FLOWSET_DB_PASSWORD, PORTAL_DB_PASSWORD.
set -euo pipefail

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
  -v operaton_password="${OPERATON_DB_PASSWORD:?}" \
  -v keycloak_password="${KEYCLOAK_DB_PASSWORD:?}" \
  -v flowset_password="${FLOWSET_DB_PASSWORD:?}" \
  -v portal_password="${PORTAL_DB_PASSWORD:?}" <<'SQL'
CREATE USER operaton WITH PASSWORD :'operaton_password';
CREATE USER keycloak WITH PASSWORD :'keycloak_password';
CREATE USER flowset WITH PASSWORD :'flowset_password';
CREATE USER portal WITH PASSWORD :'portal_password';

CREATE SCHEMA operaton AUTHORIZATION operaton;
CREATE SCHEMA keycloak AUTHORIZATION keycloak;
CREATE SCHEMA flowset AUTHORIZATION flowset;
CREATE SCHEMA portal AUTHORIZATION portal;

ALTER USER operaton SET search_path TO operaton;
ALTER USER keycloak SET search_path TO keycloak;
ALTER USER flowset SET search_path TO flowset;
ALTER USER portal SET search_path TO portal;
SQL
