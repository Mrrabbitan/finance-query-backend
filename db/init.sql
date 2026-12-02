-- Docker PostgreSQL initialization only, run by the container's superuser.
-- These objects are the new MVP's synthetic fixture, not customer physical DDL.
-- Required environment variables are supplied by Compose, never stored here.
\set ON_ERROR_STOP on
\getenv app_password FINANCE_APP_PASSWORD
\getenv reader_password FINANCE_READER_PASSWORD
\if :{?app_password}
\else
  \echo 'FINANCE_APP_PASSWORD must be set'
  \quit 3
\endif
\if :{?reader_password}
\else
  \echo 'FINANCE_READER_PASSWORD must be set'
  \quit 3
\endif
SELECT length(:'app_password') > 0 AND length(:'reader_password') > 0 AS passwords_present \gset
\if :passwords_present
\else
  \echo 'Database passwords must not be empty'
  \quit 3
\endif

CREATE ROLE finance_app LOGIN PASSWORD :'app_password'
  NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION;
CREATE ROLE finance_reader LOGIN PASSWORD :'reader_password'
  NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION;

-- finance_control is created by POSTGRES_DB, not by a previous PoC.
ALTER DATABASE finance_control OWNER TO finance_app;
REVOKE ALL ON DATABASE finance_control FROM PUBLIC;
GRANT CONNECT ON DATABASE finance_control TO finance_app;
\connect finance_control
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO finance_app;

CREATE DATABASE finance_mock;
REVOKE ALL ON DATABASE finance_mock FROM PUBLIC;
GRANT CONNECT ON DATABASE finance_mock TO finance_reader;
ALTER ROLE finance_reader IN DATABASE finance_mock SET default_transaction_read_only = on;
ALTER ROLE finance_reader IN DATABASE finance_mock SET statement_timeout = '5s';
ALTER ROLE finance_reader IN DATABASE finance_mock SET lock_timeout = '1s';
ALTER ROLE finance_reader IN DATABASE finance_mock SET idle_in_transaction_session_timeout = '10s';
ALTER ROLE finance_reader IN DATABASE finance_mock SET search_path = sandbox, pg_catalog;

\connect finance_mock
REVOKE ALL ON SCHEMA public FROM PUBLIC;
CREATE SCHEMA sandbox;
REVOKE ALL ON SCHEMA sandbox FROM PUBLIC;
GRANT USAGE ON SCHEMA sandbox TO finance_reader;

CREATE TABLE sandbox.asset_original_value_fixture (
    ledger varchar(16) NOT NULL,
    period varchar(7) NOT NULL CHECK (period ~ '^[0-9]{4}-[0-9]{2}$'),
    asset_code varchar(32) NOT NULL,
    card_original_value numeric(20,8) NOT NULL,
    period_original_balance numeric(24,12),
    period_row_matches boolean NOT NULL,
    mock_wcqj integer NOT NULL,
    mock_threshold integer NOT NULL,
    PRIMARY KEY (ledger, period, asset_code)
);
COMMENT ON TABLE sandbox.asset_original_value_fixture IS
  'Synthetic local MVP fixture. Not customer business rows or confirmed customer physical ER.';
COMMENT ON COLUMN sandbox.asset_original_value_fixture.mock_wcqj IS
  'Demonstration integer only; does not infer the real WCQJ type or business name.';
COMMENT ON COLUMN sandbox.asset_original_value_fixture.mock_threshold IS
  'Explicit mock threshold; does not infer the original captured parameter value or role.';

INSERT INTO sandbox.asset_original_value_fixture
 (ledger, period, asset_code, card_original_value, period_original_balance,
  period_row_matches, mock_wcqj, mock_threshold)
VALUES
 ('L001', '2025-06', 'A001', 100000.00000000, 120000.000000000000, true, 202507, 202506),
 ('L001', '2025-06', 'A002',  80000.00000000,  90000.000000000000, false, 202507, 202506),
 ('L001', '2025-06', 'A003',  60000.00000000,  65000.000000000000, true, 202506, 202506),
 ('L001', '2025-06', 'A004',   1000.12500000,                  NULL, true, 202507, 202506),
 ('L002', '2025-06', 'A001', 300000.00000000, 350000.000000000000, true, 202507, 202506),
 ('L002', '2025-06', 'A002', 160000.00000000, 175000.000000000000, false, 202507, 202506);

-- An object-granted, immutable read projection. This does not execute customer
-- MERGE/INSERT/UPDATE statements or claim that IF09 has been integrated.
CREATE VIEW sandbox.asset_original_value
WITH (security_barrier = true)
AS
SELECT ledger, period, asset_code,
       CASE WHEN period_row_matches AND mock_wcqj > mock_threshold
            THEN round(coalesce(period_original_balance, 0), 8)
            ELSE card_original_value
       END::numeric(20,8) AS original_value,
       CASE WHEN period_row_matches AND mock_wcqj > mock_threshold
            THEN 'mock_period_override'
            ELSE 'mock_card_base'
       END::varchar(32) AS value_source
FROM sandbox.asset_original_value_fixture;
COMMENT ON VIEW sandbox.asset_original_value IS
  'Mock-only original-value rule: matching period row plus strict WCQJ > threshold; otherwise retain card base. No real amounts reconciled.';

REVOKE ALL ON ALL TABLES IN SCHEMA sandbox FROM PUBLIC, finance_reader;
GRANT SELECT ON sandbox.asset_original_value TO finance_reader;
-- Deliberately no base-table SELECT, INSERT/UPDATE/DELETE, schema CREATE,
-- database TEMP, cross-database CONNECT or governance writes for finance_reader.

\unset app_password
\unset reader_password
