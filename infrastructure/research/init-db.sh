#!/bin/sh
set -eu
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" -v reader_password="$GRAFANA_DB_PASSWORD" <<'SQL'
CREATE ROLE grafana_reader LOGIN PASSWORD :'reader_password';
ALTER ROLE grafana_reader SET default_transaction_read_only = on;
GRANT CONNECT ON DATABASE research TO grafana_reader;
GRANT USAGE ON SCHEMA public TO grafana_reader;
ALTER DEFAULT PRIVILEGES FOR ROLE research IN SCHEMA public GRANT SELECT ON TABLES TO grafana_reader;
CREATE TABLE IF NOT EXISTS research_points(
 study text NOT NULL,kind text NOT NULL,run text NOT NULL,metric text NOT NULL,
 series text NOT NULL,x double precision NOT NULL,value double precision NOT NULL,
 PRIMARY KEY(study,kind,run,metric,series,x));
GRANT SELECT ON research_points TO grafana_reader;
SQL
