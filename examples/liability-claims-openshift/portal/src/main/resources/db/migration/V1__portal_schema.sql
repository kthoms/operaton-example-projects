-- Schema "portal" of the shared PostgreSQL (created and owned by the stack's init script; Flyway runs in it).

create table policy (
    policy_number   varchar(20)  primary key,
    holder_username varchar(100) not null,
    holder_name     varchar(200) not null,
    holder_email    varchar(200) not null,
    active          boolean      not null,
    coverage_sum    bigint       not null,  -- whole euros
    deductible      bigint       not null   -- whole euros
);

-- Claim numbers are CLM-YYYY-NNNNNN: the year of the report and this sequence.
create sequence claim_number_seq;

create table claim (
    claim_number    varchar(20)  primary key,
    policy_number   varchar(20)  not null references policy,
    holder_username varchar(100) not null,
    incident_date   date         not null,
    description     text         not null,
    stated_amount   bigint       not null,  -- whole euros
    created_at      timestamptz  not null default now()
);
create index claim_holder_idx on claim (holder_username);

create table claim_document (
    id           bigserial    primary key,
    claim_number varchar(20)  not null references claim on delete cascade,
    file_name    varchar(255) not null,
    content_type varchar(100) not null,
    size         bigint       not null,
    content      bytea        not null,
    uploaded_at  timestamptz  not null default now()
);
create index claim_document_claim_idx on claim_document (claim_number);

-- One payment per claim: a retried payment instruction finds the existing record.
create table payment (
    claim_number varchar(20) primary key references claim,
    amount       bigint      not null,      -- whole euros
    paid_at      timestamptz not null default now()
);
