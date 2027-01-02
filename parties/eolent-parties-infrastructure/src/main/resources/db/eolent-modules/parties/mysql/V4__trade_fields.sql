-- PRD C1: the trade name, the tax regime and the state registration of a company, all free text.
alter table parties_company add column trade_name varchar(255) null;
alter table parties_company add column tax_regime varchar(50) null;
alter table parties_company add column state_registration varchar(50) null;
