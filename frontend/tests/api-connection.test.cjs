const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");
const { buildSync } = require("esbuild");

function load(fetch) {
  const source = readFileSync(path.resolve(__dirname, "../src/api.ts"), "utf8");
  const bundle = buildSync({
    stdin: { contents: source, loader: "ts" },
    write: false, format: "cjs", define: { "import.meta.env": "{}" },
  });
  const module = { exports: {} };
  vm.runInNewContext(bundle.outputFiles[0].text, {
    module, exports: module.exports, fetch, Error, Headers, FormData,
  });
  return module.exports;
}

test("authentication connection failures explain the unavailable backend and allow retry", async () => {
  let attempts = 0;
  const api = load(async () => {
    if (++attempts === 1) throw new TypeError("Failed to fetch");
    return { ok: true, json: async () => ({ token: "retry", headerName: "X-XSRF-TOKEN" }) };
  });
  await assert.rejects(api.securityToken(), /无法连接后端服务.*管理员初始密码/);
  assert.equal((await api.securityToken()).token, "retry");
  assert.equal(attempts, 2);
});

test("business requests use the same readable connection error", async () => {
  const api = load(async () => { throw new TypeError("Failed to fetch"); });
  await assert.rejects(api.api("/modules"), /无法连接后端服务/);
});

test("intentional request cancellation is not reported as a backend failure", async () => {
  const cancelled = new Error("Cancelled");
  cancelled.name = "AbortError";
  const api = load(async () => { throw cancelled; });
  await assert.rejects(api.api("/modules"), (error) => error === cancelled);
});
