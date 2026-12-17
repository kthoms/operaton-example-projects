-- The demo policyholders of the Keycloak realm "capitol" (one policy each, linked by the Keycloak username).
insert into policy (policy_number, holder_username, holder_name, holder_email, active, coverage_sum, deductible) values
    ('PHV-100001', 'pwagner', 'Petra Wagner',  'pwagner@example.org', true,  10000000, 150),
    ('PHV-100002', 'mkoenig', 'Michael König', 'mkoenig@example.org', true,   5000000, 250),
    -- expired: shows a non-coverage path that is not the LLM's
    ('PHV-100003', 'sbecker', 'Sabine Becker', 'sbecker@example.org', false, 10000000, 150);
