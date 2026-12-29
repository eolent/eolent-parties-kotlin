-- PRD C6: the comparison form of a tax number (tax_key) and the one company that holds it (tax_claim). PRD C8: further
-- numbers. PRD D6: the position of the memberships of people erased before. MySQL commits each schema statement by itself
-- and the data is committed batch by batch, so every step looks first whether it was done: after a failure, remove the
-- failed row from the module's history (Flyway repair) and run the migration again.
drop procedure if exists parties_upgrade_v3;

delimiter $$
create procedure parties_upgrade_v3()
begin
    if not exists (select 1 from information_schema.columns where table_schema = database() and table_name = 'parties_company' and column_name = 'tax_key') then
        alter table parties_company add column tax_key varchar(52) null;
    end if;
    if not exists (select 1 from information_schema.columns where table_schema = database() and table_name = 'parties_company' and column_name = 'tax_claim') then
        alter table parties_company add column tax_claim varchar(52) null;
    end if;
    if not exists (select 1 from information_schema.statistics where table_schema = database() and table_name = 'parties_company' and index_name = 'ix_parties_company_tax_key') then
        create index ix_parties_company_tax_key on parties_company (tenant_id, tax_key);
    end if;

    -- unique_scope is type:country, null for "other": a null is never equal to another null in a unique index.
    create table if not exists parties_company_number (
        id binary(16) not null primary key,
        tenant_id binary(16) not null,
        company_id binary(16) not null,
        type varchar(20) not null,
        value varchar(50) not null,
        value_key varchar(52) not null,
        country varchar(2) null,
        label varchar(100) null,
        unique_scope varchar(23) null,
        created_at datetime(6) not null,
        constraint uq_parties_company_number_value unique (tenant_id, unique_scope, value_key),
        constraint uq_parties_company_number_type unique (tenant_id, company_id, unique_scope),
        key ix_parties_company_number_company (tenant_id, company_id),
        key ix_parties_company_number_key (tenant_id, value_key),
        constraint fk_parties_company_number_company foreign key (tenant_id, company_id) references parties_company (tenant_id, id) on delete cascade
    ) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_0900_bin;

    -- The comparison form as PartyText.taxKey builds it, in batches.
    fill_keys: loop
        update parties_company set tax_key = case
                when (substring(tax_number, 1, 2) in ('AT', 'BE', 'BG', 'CY', 'CZ', 'DE', 'DK', 'EE', 'EL', 'ES', 'FI', 'FR', 'HR', 'HU', 'IE', 'IT', 'LT', 'LU', 'LV', 'MT', 'NL', 'PL', 'PT', 'RO', 'SE', 'SI', 'SK', 'XI')
                        or (country = 'GB' and substring(tax_number, 1, 2) = 'GB'))
                    and substring(tax_number, 3) regexp '[0-9]'
                    then tax_number
                else concat(case when country = 'GR' then 'EL' else coalesce(country, '') end, tax_number)
            end
        where tax_number is not null and tax_key is null
        limit 1000;
        if row_count() = 0 then
            leave fill_keys;
        end if;
        commit;
    end loop;

    -- The oldest company of each comparison form holds it (by creation time, then id).
    fill_claims: loop
        update parties_company t join (
            select c.id from parties_company c
            where c.tax_key is not null and c.tax_claim is null and not exists (
                select 1 from parties_company o
                where o.tenant_id = c.tenant_id and o.tax_key = c.tax_key and o.id <> c.id
                    and (o.tax_claim is not null or o.created_at < c.created_at or (o.created_at = c.created_at and o.id < c.id)))
            limit 1000
        ) batch on batch.id = t.id
        set t.tax_claim = t.tax_key;
        if row_count() = 0 then
            leave fill_claims;
        end if;
        commit;
    end loop;
    commit;

    if not exists (select 1 from information_schema.statistics where table_schema = database() and table_name = 'parties_company' and index_name = 'uq_parties_company_tax_claim') then
        alter table parties_company add constraint uq_parties_company_tax_claim unique (tenant_id, tax_claim);
    end if;

    -- The answer of a membership shows the position, so a cleared one gets a new version.
    update parties_membership m
    set m.position = null, m.etag = replace(uuid(), '-', ''), m.updated_at = utc_timestamp(6), m.lock_version = m.lock_version + 1
    where m.position is not null and exists (
        select 1 from parties_person p where p.tenant_id = m.tenant_id and p.id = m.person_id and p.erased_at is not null);
    commit;
end$$
delimiter ;

call parties_upgrade_v3();
drop procedure parties_upgrade_v3;
