-- V1 -> V2. Run after the current V1 business schema, with the application stopped.
-- psql -v ON_ERROR_STOP=1 -f docs/V2/数据库迁移.sql
-- No plaintext/default password. First startup initializes admin from a secret environment variable.
BEGIN;
SET LOCAL lock_timeout = '10s';
SELECT pg_advisory_xact_lock(20261122, 2);

CREATE TABLE IF NOT EXISTS core.users (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username VARCHAR(40) NOT NULL UNIQUE,
    display_name VARCHAR(80) NOT NULL,
    password_hash VARCHAR(100),
    role VARCHAR(16) NOT NULL DEFAULT 'USER' CHECK (role IN ('ADMIN', 'USER')),
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DISABLED')),
    must_change_password BOOLEAN NOT NULL DEFAULT FALSE,
    bootstrap_admin BOOLEAN NOT NULL DEFAULT FALSE,
    failed_attempts INTEGER NOT NULL DEFAULT 0,
    locked_until TIMESTAMPTZ,
    last_login_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT users_username_normalized CHECK (username = lower(username) AND username ~ '^[a-z0-9_]{3,40}$'),
    CONSTRAINT users_password_check CHECK (password_hash IS NOT NULL OR bootstrap_admin),
    CONSTRAINT users_bootstrap_role_check CHECK (NOT bootstrap_admin OR role = 'ADMIN')
);
CREATE UNIQUE INDEX IF NOT EXISTS users_single_bootstrap_idx ON core.users (bootstrap_admin) WHERE bootstrap_admin;

CREATE TABLE IF NOT EXISTS core.user_sessions (
    token_hash CHAR(64) PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES core.users(id) ON DELETE CASCADE,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS user_sessions_user_idx ON core.user_sessions(user_id);
CREATE INDEX IF NOT EXISTS user_sessions_expiry_idx ON core.user_sessions(expires_at);

DO $migration$
DECLARE
    admin_id BIGINT;
    table_name TEXT;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM core.users WHERE bootstrap_admin) THEN
        IF EXISTS (SELECT 1 FROM core.users WHERE username = 'admin') THEN
            RAISE EXCEPTION 'Reserved admin username already exists without bootstrap marker; resolve manually';
        END IF;
        INSERT INTO core.users(username, display_name, role, must_change_password, bootstrap_admin)
        VALUES ('admin', '系统管理员', 'ADMIN', TRUE, TRUE);
    END IF;
    SELECT id INTO STRICT admin_id FROM core.users WHERE bootstrap_admin AND role = 'ADMIN';
    FOREACH table_name IN ARRAY ARRAY['modules', 'tags', 'documents', 'interview_questions', 'github_projects']
    LOOP
        IF to_regclass('core.' || table_name) IS NULL THEN
            RAISE EXCEPTION 'Missing V1 table core.%; run the current V1 schema first', table_name;
        END IF;
        EXECUTE format('LOCK TABLE core.%I IN SHARE ROW EXCLUSIVE MODE', table_name);
        EXECUTE format('ALTER TABLE core.%I ADD COLUMN IF NOT EXISTS created_by BIGINT REFERENCES core.users(id)', table_name);
        EXECUTE format('ALTER TABLE core.%I ADD COLUMN IF NOT EXISTS owner_id BIGINT REFERENCES core.users(id)', table_name);
        EXECUTE format('UPDATE core.%I SET created_by = $1 WHERE created_by IS NULL', table_name) USING admin_id;
        EXECUTE format('UPDATE core.%I SET owner_id = created_by WHERE owner_id IS NULL', table_name);
        EXECUTE format('ALTER TABLE core.%I ALTER COLUMN created_by SET NOT NULL', table_name);
        EXECUTE format('ALTER TABLE core.%I ALTER COLUMN owner_id SET NOT NULL', table_name);
        EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON core.%I(created_by, id)', table_name || '_creator_idx', table_name);
    END LOOP;
END
$migration$;

-- Identical repositories can be independently collected by different users.
DROP INDEX IF EXISTS core.github_projects_category_name_key;
DROP INDEX IF EXISTS core.github_projects_category_remote_key;
CREATE UNIQUE INDEX IF NOT EXISTS github_projects_creator_category_name_key
    ON core.github_projects(created_by, category, lower(full_name));
CREATE UNIQUE INDEX IF NOT EXISTS github_projects_creator_category_remote_key
    ON core.github_projects(created_by, category, github_repo_id) WHERE github_repo_id IS NOT NULL;

ALTER TABLE core.github_projects ADD COLUMN IF NOT EXISTS module_id UUID REFERENCES core.modules(id) ON DELETE SET NULL;
CREATE INDEX IF NOT EXISTS github_projects_module_idx ON core.github_projects(module_id);
CREATE TABLE IF NOT EXISTS core.github_project_tags (
    project_id BIGINT NOT NULL REFERENCES core.github_projects(id) ON DELETE CASCADE,
    tag_id UUID NOT NULL REFERENCES core.tags(id) ON DELETE CASCADE,
    PRIMARY KEY(project_id, tag_id)
);
CREATE INDEX IF NOT EXISTS github_project_tags_tag_idx ON core.github_project_tags(tag_id);

COMMIT;
