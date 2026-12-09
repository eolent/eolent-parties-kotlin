-- The tables of the Parties module (hub docs/erd/parties.md). Every table is tenant-scoped: every row carries its tenant,
-- and every foreign key names the tenant too, so a reference can never cross tenants.
create table parties_person (
    id binary(16) not null primary key,
    tenant_id binary(16) not null,
    first_name varchar(100) not null,
    last_name varchar(100) not null,
    title varchar(50) null,
    email varchar(320) null,
    phone varchar(50) null,
    language varchar(10) null,
    note varchar(2000) null,
    name_key varchar(200) not null,
    status varchar(20) not null,
    erased_at datetime(6) null,
    legacy_id varchar(100) null,
    etag varchar(64) not null,
    created_at datetime(6) not null,
    updated_at datetime(6) not null,
    lock_version bigint not null,
    constraint uq_parties_person_key unique (tenant_id, id),
    constraint uq_parties_person_email unique (tenant_id, email),
    constraint uq_parties_person_legacy unique (tenant_id, legacy_id)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_0900_bin;
create index ix_parties_person_name_key on parties_person (tenant_id, name_key);
create index ix_parties_person_name on parties_person (tenant_id, last_name, first_name);
create index ix_parties_person_created on parties_person (tenant_id, created_at, id);

create table parties_company (
    id binary(16) not null primary key,
    tenant_id binary(16) not null,
    kind varchar(20) not null,
    name varchar(255) not null,
    registration_number varchar(50) null,
    tax_number varchar(50) null,
    country varchar(2) null,
    email varchar(320) null,
    phone varchar(50) null,
    language varchar(10) null,
    note varchar(2000) null,
    person_id binary(16) null,
    status varchar(20) not null,
    erased_at datetime(6) null,
    legacy_id varchar(100) null,
    etag varchar(64) not null,
    created_at datetime(6) not null,
    updated_at datetime(6) not null,
    lock_version bigint not null,
    constraint uq_parties_company_key unique (tenant_id, id),
    -- A number is unique per country within a tenant; a null is never equal to another null in a unique index.
    constraint uq_parties_company_registration unique (tenant_id, country, registration_number),
    constraint uq_parties_company_tax unique (tenant_id, country, tax_number),
    constraint uq_parties_company_legacy unique (tenant_id, legacy_id),
    -- A person is linked to at most one company record.
    constraint uq_parties_company_person unique (tenant_id, person_id),
    constraint fk_parties_company_person foreign key (tenant_id, person_id) references parties_person (tenant_id, id)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_0900_bin;
create index ix_parties_company_name on parties_company (tenant_id, name);
create index ix_parties_company_email on parties_company (tenant_id, email);
create index ix_parties_company_created on parties_company (tenant_id, created_at, id);

create table parties_company_address (
    id binary(16) not null primary key,
    tenant_id binary(16) not null,
    company_id binary(16) not null,
    type varchar(20) not null,
    line1 varchar(255) not null,
    line2 varchar(255) null,
    city varchar(100) not null,
    postal_code varchar(20) null,
    region varchar(100) null,
    country varchar(2) not null,
    is_primary boolean not null,
    primary_marker boolean null,
    created_at datetime(6) not null,
    -- At most one primary address per company: the marker is true for the primary one and null for the others.
    constraint uq_parties_address_primary unique (tenant_id, company_id, primary_marker),
    constraint fk_parties_address_company foreign key (tenant_id, company_id) references parties_company (tenant_id, id) on delete cascade
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_0900_bin;
create index ix_parties_address_company on parties_company_address (tenant_id, company_id);

create table parties_person_distinct_pair (
    tenant_id binary(16) not null,
    person_a_id binary(16) not null,
    person_b_id binary(16) not null,
    confirmed_by binary(16) not null,
    confirmed_at datetime(6) not null,
    primary key (tenant_id, person_a_id, person_b_id),
    constraint fk_parties_pair_a foreign key (tenant_id, person_a_id) references parties_person (tenant_id, id) on delete cascade,
    constraint fk_parties_pair_b foreign key (tenant_id, person_b_id) references parties_person (tenant_id, id)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_0900_bin;

create table parties_relationship_name (
    id binary(16) not null primary key,
    tenant_id binary(16) not null,
    code varchar(50) not null,
    is_active boolean not null,
    legacy_id varchar(100) null,
    etag varchar(64) not null,
    created_at datetime(6) not null,
    updated_at datetime(6) not null,
    lock_version bigint not null,
    constraint uq_parties_relationship_name_key unique (tenant_id, id),
    constraint uq_parties_relationship_name_code unique (tenant_id, code),
    constraint uq_parties_relationship_name_legacy unique (tenant_id, legacy_id)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_0900_bin;

create table parties_relationship_name_text (
    tenant_id binary(16) not null,
    relationship_name_id binary(16) not null,
    language varchar(10) not null,
    text varchar(100) not null,
    primary key (tenant_id, relationship_name_id, language),
    constraint fk_parties_name_text_name foreign key (tenant_id, relationship_name_id) references parties_relationship_name (tenant_id, id) on delete cascade
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_0900_bin;

create table parties_membership (
    id binary(16) not null primary key,
    tenant_id binary(16) not null,
    company_id binary(16) not null,
    person_id binary(16) not null,
    relationship_name_id binary(16) not null,
    position varchar(100) null,
    valid_from date not null,
    valid_to date null,
    reports_to_membership_id binary(16) null,
    legacy_id varchar(100) null,
    etag varchar(64) not null,
    created_at datetime(6) not null,
    updated_at datetime(6) not null,
    lock_version bigint not null,
    -- The manager is a membership of the same company and the same tenant; a null manager (a root of the tree) skips the check.
    constraint uq_parties_membership_key unique (tenant_id, company_id, id),
    constraint uq_parties_membership_legacy unique (tenant_id, legacy_id),
    constraint ck_parties_membership_period check (valid_to is null or valid_to >= valid_from),
    constraint fk_parties_membership_manager foreign key (tenant_id, company_id, reports_to_membership_id) references parties_membership (tenant_id, company_id, id),
    constraint fk_parties_membership_company foreign key (tenant_id, company_id) references parties_company (tenant_id, id),
    constraint fk_parties_membership_person foreign key (tenant_id, person_id) references parties_person (tenant_id, id),
    constraint fk_parties_membership_name foreign key (tenant_id, relationship_name_id) references parties_relationship_name (tenant_id, id)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_0900_bin;
create index ix_parties_membership_company on parties_membership (tenant_id, company_id);
create index ix_parties_membership_person on parties_membership (tenant_id, person_id);
create index ix_parties_membership_manager on parties_membership (tenant_id, reports_to_membership_id);
create index ix_parties_membership_name on parties_membership (tenant_id, relationship_name_id);
create index ix_parties_membership_created on parties_membership (tenant_id, created_at, id);

-- A keyed hash of the legacy identifier of an erased record: never the identifier itself.
create table parties_legacy_tombstone (
    tenant_id binary(16) not null,
    entity_type varchar(20) not null,
    key_hash varchar(100) not null,
    erased_at datetime(6) not null,
    primary key (tenant_id, entity_type, key_hash)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_0900_bin;
