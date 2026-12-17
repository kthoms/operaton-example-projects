-- One database "capitol" with one schema and one user per service (design spec section 6.1).
-- Runs once in the database via /docker-entrypoint-initdb.d/.

CREATE USER operaton WITH PASSWORD 'operaton';
CREATE USER keycloak WITH PASSWORD 'keycloak';
CREATE USER flowset WITH PASSWORD 'flowset';
CREATE USER portal WITH PASSWORD 'portal';

CREATE SCHEMA operaton AUTHORIZATION operaton;
CREATE SCHEMA keycloak AUTHORIZATION keycloak;
CREATE SCHEMA flowset AUTHORIZATION flowset;
CREATE SCHEMA portal AUTHORIZATION portal;

ALTER USER operaton SET search_path TO operaton;
ALTER USER keycloak SET search_path TO keycloak;
ALTER USER flowset SET search_path TO flowset;
ALTER USER portal SET search_path TO portal;
