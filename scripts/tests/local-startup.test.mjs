import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { spawnSync } from "node:child_process";
import { test } from "node:test";

const script = readFileSync(new URL("../start-local.sh", import.meta.url), "utf8");
const start = script.indexOf("wait_for_java() {");
const end = script.indexOf('\nstart_process "java-api"', start);
assert.ok(start >= 0 && end > start);
const wait = script.slice(start, end);
function run(mocks) {
  return spawnSync("bash", ["-c", `
set -eu
PID_DIR=/fixture
LOG_DIR=/fixture
cat() { printf '123'; }
sleep() { :; }
${mocks}
${wait}
wait_for_java
`], { encoding: "utf8", timeout: 3000 });
}

test("startup does not report success when Java has exited", () => {
  const result = run("kill() { return 1; }\ncurl() { return 0; }");
  assert.equal(result.status, 1);
  assert.match(result.stderr, /Java API failed to start/);
});

test("startup waits for a stable authentication endpoint and uses SERVER_PORT", () => {
  const result = run(`SERVER_PORT=18080
kill() { return 0; }
curl() { [[ "\${*: -1}" == "http://127.0.0.1:18080/api/v1/auth/csrf" ]]; }`);
  assert.equal(result.status, 0, result.stderr);
});

test("startup timeout reports migration and initial password checks", () => {
  const result = run("WORKBENCH_STARTUP_TIMEOUT_SECONDS=0");
  assert.equal(result.status, 1);
  assert.match(result.stderr, /check V2 migration and initial admin password/);
});
