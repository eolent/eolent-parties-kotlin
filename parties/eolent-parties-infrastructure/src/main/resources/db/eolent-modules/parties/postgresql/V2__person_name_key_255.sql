-- The key of a name is both names joined by a space: two names of 100 characters make 201, which varchar(200) refused.
-- Widening a varchar keeps every row and does not rewrite the table.
alter table parties_person alter column name_key type varchar(255);
