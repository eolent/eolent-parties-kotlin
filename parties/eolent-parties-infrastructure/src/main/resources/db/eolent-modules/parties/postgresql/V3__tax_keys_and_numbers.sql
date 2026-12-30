-- PRD C6: the comparison form of a tax number (tax_key) and the one company that holds it (tax_claim). PRD C8: further
-- numbers. PRD D6: the position of the memberships of people erased before. PostgreSQL runs the whole file in one
-- transaction, so a failure leaves nothing behind and the migration is simply run again.
alter table parties_company add column tax_key varchar(52) null;
alter table parties_company add column tax_claim varchar(52) null;
create index ix_parties_company_tax_key on parties_company (tenant_id, tax_key);

create table parties_company_number (
    id uuid not null primary key,
    tenant_id uuid not null,
    company_id uuid not null,
    type varchar(20) not null,
    value varchar(50) not null,
    value_key varchar(52) not null,
    country varchar(2) null,
    label varchar(100) null,
    -- type:country, null for "other": a null is never equal to another null in a unique index, so neither one constrains it.
    unique_scope varchar(23) null,
    created_at timestamp(6) with time zone not null,
    constraint uq_parties_company_number_value unique (tenant_id, unique_scope, value_key),
    constraint uq_parties_company_number_type unique (tenant_id, company_id, unique_scope),
    constraint fk_parties_company_number_company foreign key (tenant_id, company_id) references parties_company (tenant_id, id) on delete cascade
);
create index ix_parties_company_number_company on parties_company_number (tenant_id, company_id);
create index ix_parties_company_number_key on parties_company_number (tenant_id, value_key);

-- The comparison form as PartyText.taxKey builds it, in batches.
do $$
declare
    changed bigint;
begin
    loop
        update parties_company set tax_key = case
                when (substring(tax_number from 1 for 2) in ('AT', 'BE', 'BG', 'CY', 'CZ', 'DE', 'DK', 'EE', 'EL', 'ES', 'FI', 'FR', 'HR', 'HU', 'IE', 'IT', 'LT', 'LU', 'LV', 'MT', 'NL', 'PL', 'PT', 'RO', 'SE', 'SI', 'SK', 'XI')
                        or (country = 'GB' and substring(tax_number from 1 for 2) = 'GB'))
                    and substring(tax_number from 3) ~ '[0-9]'
                    then tax_number
                else concat(case when country = 'GR' then 'EL' else country end, tax_number)
            end
        where id in (select id from parties_company where tax_number is not null and tax_key is null limit 1000);
        get diagnostics changed = row_count;
        exit when changed = 0;
    end loop;

    -- The oldest company of each comparison form holds it (by creation time, then id).
    loop
        update parties_company set tax_claim = tax_key
        where id in (
            select c.id from parties_company c
            where c.tax_key is not null and c.tax_claim is null and not exists (
                select 1 from parties_company o
                where o.tenant_id = c.tenant_id and o.tax_key = c.tax_key and o.id <> c.id
                    and (o.tax_claim is not null or o.created_at < c.created_at or (o.created_at = c.created_at and o.id < c.id)))
            limit 1000);
        get diagnostics changed = row_count;
        exit when changed = 0;
    end loop;
end $$;

alter table parties_company add constraint uq_parties_company_tax_claim unique (tenant_id, tax_claim);

-- The answer of a membership shows the position, so a cleared one gets a new version.
update parties_membership m
set position = null, etag = replace(gen_random_uuid()::text, '-', ''), updated_at = now(), lock_version = m.lock_version + 1
where m.position is not null and exists (
    select 1 from parties_person p where p.tenant_id = m.tenant_id and p.id = m.person_id and p.erased_at is not null);
