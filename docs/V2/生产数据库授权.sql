-- psql only. Read secrets from the environment, not command-line arguments or Git.
\set ON_ERROR_STOP on
\getenv app_user APP_DB_USER
\getenv app_password APP_DB_PASSWORD
\getenv worker_user WORKER_DB_USER
\getenv worker_password WORKER_DB_PASSWORD
BEGIN;
SELECT length(:'app_password') >= 24 AND length(:'worker_password') >= 24
   AND :'app_user' <> :'worker_user' AND :'app_user' <> current_user
   AND :'worker_user' <> current_user AS valid \gset
\if :valid
\else
  \echo 'Use distinct application/worker/owner roles and passwords of at least 24 characters.'
  ROLLBACK;
  \quit 1
\endif
SELECT format('CREATE ROLE %I LOGIN', :'app_user')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'app_user') \gexec
SELECT format('CREATE ROLE %I LOGIN', :'worker_user')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'worker_user') \gexec
SELECT format('ALTER ROLE %I WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS PASSWORD %L', :'app_user', :'app_password') \gexec
SELECT format('ALTER ROLE %I WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS PASSWORD %L', :'worker_user', :'worker_password') \gexec
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA core TO :"app_user";
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA core TO :"app_user";
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA core TO :"app_user";
GRANT USAGE ON SCHEMA core, rag TO :"worker_user";
GRANT SELECT, UPDATE ON core.documents, core.index_jobs TO :"worker_user";
GRANT SELECT, INSERT, UPDATE, DELETE ON rag.document_chunks TO :"worker_user";
COMMIT;
