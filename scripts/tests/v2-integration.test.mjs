import assert from "node:assert/strict";
import { mkdtempSync, mkdirSync, readFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";

const root = fileURLToPath(new URL("../../", import.meta.url));
const temp = mkdtempSync(path.join(tmpdir(), "wb-v2-"));
const data = path.join(temp, "data");
const socket = path.join(temp, "socket");
mkdirSync(socket);
let started = false;
function run(program, args, input, env) {
  const result = spawnSync(program, args, { input, encoding: "utf8", cwd: root, env: { ...process.env, ...env }, maxBuffer: 8 * 1024 * 1024 });
  if (result.status !== 0) throw new Error(`${program} failed:\n${result.stderr}\n${result.stdout}`);
  return result.stdout;
}
function sql(source) {
  return run("psql", ["-X", "-h", socket, "-p", "55443", "-U", "v2_test", "-d", "postgres", "-v", "ON_ERROR_STOP=1", "-Atq"], source);
}
try {
  run("initdb", ["-D", data, "--no-locale", "--encoding=UTF8", "--auth=trust", "-U", "v2_test"]);
  run("pg_ctl", ["-D", data, "-l", path.join(temp, "postgres.log"), "-o", `-h 127.0.0.1 -k ${socket} -p 55443 -F`, "-w", "start"]);
  started = true;
  sql(readFileSync(path.join(root, "infra/postgres/init/001-create-schemas.sql"), "utf8"));
  const schema = readFileSync(path.join(root, "infra/postgres/init/002-create-business-tables.sql"), "utf8");
  sql(schema);
  sql(`INSERT INTO core.modules(id,name) VALUES ('10000000-0000-0000-0000-000000000001','Agent');
    INSERT INTO core.tags(id,name) VALUES ('20000000-0000-0000-0000-000000000001','legacy-tag');
    INSERT INTO core.documents(id,title,content) VALUES (gen_random_uuid(),'legacy-doc','legacy-content');
    INSERT INTO core.interview_questions(question,answer,follow_up_questions) VALUES ('legacy-question','legacy-answer','legacy-follow-up');
    INSERT INTO core.github_projects(category,full_name,repository_url) VALUES ('LEARNING','legacy/project','https://github.com/legacy/project');`);
  const before = sql("SELECT id,question,answer,follow_up_questions FROM core.interview_questions ORDER BY id;");
  const migration = readFileSync(path.join(root, "docs/V2/数据库迁移.sql"), "utf8");
  sql(migration);
  const snapshot = sql("SELECT row_to_json(q)::text FROM core.interview_questions q ORDER BY id;");
  sql(migration);
  assert.equal(sql("SELECT row_to_json(q)::text FROM core.interview_questions q ORDER BY id;"), snapshot);
  assert.equal(sql("SELECT id,question,answer,follow_up_questions FROM core.interview_questions ORDER BY id;"), before);
  for (const table of ["modules", "tags", "documents", "interview_questions", "github_projects"]) {
    assert.equal(sql(`SELECT count(*) FROM core.${table} WHERE created_by IS NULL OR owner_id <> created_by;`).trim(), "0");
  }
  console.log("Migration replay and legacy preservation passed.");
  const roleEnv = { APP_DB_USER: "v2_app", APP_DB_PASSWORD: "Test-application-database-password",
    WORKER_DB_USER: "v2_worker", WORKER_DB_PASSWORD: "Test-worker-database-password" };
  run("psql", ["-X", "-h", socket, "-p", "55443", "-U", "v2_test", "-d", "postgres"],
    readFileSync(path.join(root, "docs/V2/生产数据库授权.sql"), "utf8"), roleEnv);
  assert.equal(sql(`SELECT has_schema_privilege('v2_app','core','CREATE')
    OR has_schema_privilege('v2_app','public','CREATE');`).trim(), "f");
  assert.equal(sql(`SELECT has_table_privilege('v2_worker','core.users','SELECT')
    OR has_table_privilege('v2_worker','core.user_sessions','SELECT');`).trim(), "f");
  assert.equal(sql(`SELECT has_table_privilege('v2_worker','core.documents','SELECT')
    AND has_table_privilege('v2_worker','core.index_jobs','UPDATE')
    AND has_table_privilege('v2_worker','rag.document_chunks','INSERT');`).trim(), "t");
  console.log("Production database least-privilege checks passed.");
  console.log(run("mvn", ["-q", "-f", "backend-java/pom.xml", "-Dtest=V2IntegrationTest", "test"], undefined,
    { WORKBENCH_TEST_DATABASE_URL: "jdbc:postgresql://127.0.0.1:55443/postgres",
      WORKBENCH_TEST_DATABASE_USER: "v2_app", WORKBENCH_TEST_DATA_DIR: path.join(temp, "uploads") }));
  sql(`INSERT INTO core.documents(id,title,content,created_by,owner_id)
    SELECT '30000000-0000-0000-0000-000000000001','worker-regression','# Agent

Worker isolation regression.',id,id FROM core.users WHERE bootstrap_admin;
    INSERT INTO core.index_jobs(id,job_type,resource_type,resource_id)
    VALUES ('40000000-0000-0000-0000-000000000001','INDEX_DOCUMENT','DOCUMENT',
      '30000000-0000-0000-0000-000000000001');`);
  const python = process.env.WORKBENCH_TEST_PYTHON ?? path.join(root, "backend-python/.venv/bin/python");
  run(python, ["-c", `import uuid
from app.indexing import process_document_job
result = process_document_job(uuid.UUID("40000000-0000-0000-0000-000000000001"))
assert result["status"] == "SUCCEEDED" and result["chunkCount"] > 0, result
`], undefined, {
    PYTHONPATH: path.join(root, "backend-python"),
    DATABASE_URL: "postgresql://v2_worker:Test-worker-database-password@127.0.0.1:55443/postgres",
  });
  assert.equal(sql(`SELECT status FROM core.documents
    WHERE id = '30000000-0000-0000-0000-000000000001';`).trim(), "INDEXED");
  assert.equal(sql(`SELECT count(*) > 0 FROM rag.document_chunks
    WHERE document_id = '30000000-0000-0000-0000-000000000001' AND embedding IS NOT NULL;`).trim(), "t");
  console.log("Low-privilege Python worker indexing regression passed.");
  // The full V1 initializer must also remain safe after per-user duplicates become possible.
  sql(schema);
  sql(migration);
  console.log("V2 integration and repeated initialization passed.");
} finally {
  if (started) run("pg_ctl", ["-D", data, "-m", "fast", "-w", "stop"]);
  rmSync(temp, { recursive: true, force: true });
}
