create role payflow_migrator login nobypassrls nocreatedb nocreaterole connection limit 5 password :'migrator_password';
create role payflow_app login nobypassrls nocreatedb nocreaterole noinherit connection limit 30 password :'app_password';
create role payflow_definer nologin nobypassrls nocreatedb nocreaterole noinherit;

grant payflow_migrator to postgres;
grant payflow_definer to payflow_migrator;
grant create on database postgres to payflow_migrator;

create extension if not exists btree_gist with schema extensions;
grant usage on schema extensions to payflow_migrator, payflow_app;

create schema payflow authorization payflow_migrator;
revoke all on schema payflow from public;
grant usage on schema payflow to payflow_app;
grant usage on schema payflow to payflow_definer;

alter default privileges for role payflow_migrator in schema payflow grant select, insert, update, delete on tables to payflow_app;
alter default privileges for role payflow_migrator in schema payflow grant usage, select on sequences to payflow_app;
alter default privileges for role payflow_migrator in schema payflow grant execute on functions to payflow_app;
alter default privileges for role payflow_migrator in schema payflow revoke execute on functions from public;

alter role payflow_migrator set search_path = payflow, public;
alter role payflow_app set search_path = payflow;
alter role payflow_app set statement_timeout = '15s';
alter role payflow_app set idle_in_transaction_session_timeout = '60s';
