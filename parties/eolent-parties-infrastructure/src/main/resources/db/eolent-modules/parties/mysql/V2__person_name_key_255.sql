-- The key of a name is both names joined by a space: two names of 100 characters make 201, which varchar(200) refused.
-- Widening a varchar keeps every row; the index (tenant_id, name_key) is maintained by the database.
alter table parties_person modify name_key varchar(255) not null;
