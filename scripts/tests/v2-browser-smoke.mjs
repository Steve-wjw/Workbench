import assert from "node:assert/strict";
import { createRequire } from "node:module";
import { mkdirSync } from "node:fs";
import path from "node:path";

const require = createRequire(process.env.WORKBENCH_PLAYWRIGHT_ROOT
  ? path.join(process.env.WORKBENCH_PLAYWRIGHT_ROOT, "package.json")
  : new URL("../../frontend/package.json", import.meta.url));
const { chromium } = require("playwright");
const browser = await chromium.launch({ headless: true,
  ...(process.env.WORKBENCH_CHROME_PATH ? { executablePath: process.env.WORKBENCH_CHROME_PATH } : {}) });
const shots = process.env.WORKBENCH_SCREENSHOT_DIR;
if (shots) mkdirSync(shots, { recursive: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const page = await context.newPage();
page.setDefaultTimeout(10000);
const errors = [];
page.on("pageerror", (error) => errors.push(error.message));
let user = null;
const users = [
  { id: 1, username: "admin", displayName: "系统管理员", role: "ADMIN", status: "ACTIVE", mustChangePassword: false },
  { id: 2, username: "member", displayName: "测试用户", role: "USER", status: "ACTIVE", mustChangePassword: false },
];
const ownership = (own) => ({ createdBy: own ? 2 : 1, ownerId: own ? 2 : 1,
  creatorName: own ? "测试用户" : "系统管理员", creatorRole: own ? "USER" : "ADMIN",
  canEdit: own || user?.role === "ADMIN", canDelete: own || user?.role === "ADMIN" });
const pageOf = (items) => ({ items, total: items.length, page: 0, size: 100 });
const sourceDocument = {
  id: "source", title: "MCP 学习资料", content: "MCP 让客户端与服务器交换工具描述。",
  sourceType: "MANUAL", status: "INDEXED", tags: [], moduleId: "m", updatedAt: "2026-12-06T00:00:00Z",
};
const savedDocuments = [];
const savedQuestions = [];
const citation = { passageId: 1, startLine: 1, endLine: 1, text: sourceDocument.content };
const drafts = ["模型草稿甲", "模型草稿乙"].map((question) => ({
  question, answer: "基于原文的回答", detailedAnswer: "详细解释", difficulty: "EASY",
  followUps: [{ question: "如何交换描述？", answer: "**根据原文回答**" }], citations: [citation],
}));
const questions = () => [
  { id: "1", question: "管理员共享面试题", answer: "**格式化答案**", tags: [], difficulty: "EASY", masteryStatus: "NOT_STARTED",
    sourceType: "MANUAL", followUpQuestions: '{"version":1,"items":[{"question":"补充追问","answer":"- 补充回答"}]}',
    ownership: ownership(false) },
  { id: "2", question: "我的面试题", answer: "Answer", tags: [], difficulty: "MEDIUM", masteryStatus: "LEARNING",
    sourceType: "MANUAL", ownership: ownership(true) },
];
await context.route("**/api/v1/**", async (route) => {
  const request = route.request();
  const url = new URL(request.url());
  const endpoint = url.pathname.replace("/api/v1", "");
  const headers = { "Access-Control-Allow-Origin": request.headers().origin ?? "http://127.0.0.1:5174",
    "Access-Control-Allow-Credentials": "true", "Access-Control-Allow-Headers": "Content-Type, X-XSRF-TOKEN",
    "Access-Control-Allow-Methods": "GET, POST, PATCH, DELETE, OPTIONS" };
  if (request.method() === "OPTIONS") return route.fulfill({ status: 204, headers });
  let status = 200, payload = {};
  if (endpoint === "/auth/csrf") payload = { token: "fixture-csrf", headerName: "X-XSRF-TOKEN", registrationEnabled: true };
  else if (endpoint === "/auth/login") {
    assert.equal(request.headers()["x-xsrf-token"], "fixture-csrf");
    user = users.find((item) => item.username === request.postDataJSON().username);
    payload = user;
  } else if (endpoint === "/auth/me") { status = user ? 200 : 401; payload = user ?? { message: "请登录" }; }
  else if (endpoint === "/auth/logout") { user = null; status = 204; }
  else if (endpoint === "/users") payload = users;
  else if (/^\/users\/\d+\/status$/.test(endpoint)) {
    const target = users.find((item) => item.id === Number(endpoint.split("/")[2]));
    target.status = request.postDataJSON().status;
    status = 204;
  } else if (endpoint === "/health/live") payload = { service: "java-api", status: "UP" };
  else if (endpoint === "/modules") payload = pageOf([{ id: "m", name: "Agent", status: "ACTIVE", ownership: ownership(false) }]);
  else if (endpoint === "/tags") payload = pageOf([]);
  else if (endpoint === "/tags/recommend" || endpoint === "/documents/source/jobs") payload = [];
  else if (endpoint === "/documents" && request.method() === "POST") {
    payload = { ...sourceDocument, ...request.postDataJSON(), id: "saved-note", ownership: ownership(true) };
    savedDocuments.push(payload);
    status = 201;
  } else if (endpoint === "/documents") payload = pageOf([{ ...sourceDocument, ownership: ownership(false) }, ...savedDocuments]);
  else if (endpoint === "/documents/assistant") {
    const input = request.postDataJSON();
    if (input.action === "ANSWER") {
      assert.equal(input.documentId, sourceDocument.id);
      payload = { questions: [], answer: { markdown: "**基于资料的答案**", citations: [citation] } };
    } else {
      assert.equal(input.action, "AUTO");
      assert.equal(input.content, sourceDocument.content);
      payload = { note: { title: "整理后的笔记", summary: "概要", markdown: "## 知识点\n\n工具描述" }, questions: drafts, partialContext: true };
    }
  } else if (endpoint === "/documents/source/generate-interview-questions") payload = { questions: drafts, partialContext: false };
  else if (endpoint === "/github-projects") payload = pageOf([]);
  else if (endpoint === "/github-projects/counts") payload = { personalDemo: 0, learning: 0 };
  else if (endpoint === "/interview-questions/batch") {
    const input = request.postDataJSON().questions;
    assert.equal(input.length, 1);
    assert.equal(input[0].question, "修改后的题目");
    assert.equal(input[0].sourceType, "DOCUMENT");
    assert.match(input[0].followUpQuestions, /如何交换描述/);
    payload = [{ ...input[0], id: "3", tags: [], ownership: ownership(true) }];
    savedQuestions.push(...payload);
    status = 201;
  } else if (endpoint === "/interview-questions") payload = pageOf([...questions(), ...savedQuestions]);
  else if (endpoint.startsWith("/interview-questions/")) payload = questions().find((item) => item.id === endpoint.split("/")[2]);
  else throw new Error(`Unexpected fixture request: ${endpoint}`);
  return route.fulfill({ status, headers, ...(status === 204 ? {} : { json: payload }) });
});
const screenshot = async (name) => {
  await page.evaluate(async () => {
    await document.fonts.ready;
    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  });
  assert.ok(await page.locator(".app-shell").count() <= 1, "Only one application shell is mounted");
  const bytes = await page.screenshot({ fullPage: true, animations: "disabled",
    ...(shots ? { path: path.join(shots, `${name}.png`) } : {}) });
  if (shots) await page.screenshot({ path: path.join(shots, `${name}-视口.png`), animations: "disabled" });
  assert.ok(bytes.length > 5000, "Rendered screenshot must be nonblank");
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth > innerWidth), false, "No horizontal page overflow");
};
const login = async (name) => {
  await page.getByLabel("用户名", { exact: true }).fill(name);
  await page.getByLabel("密码", { exact: true }).fill("Fixture-password-2026");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.getByRole("navigation").waitFor();
};
const checkGithubLayout = async (stacked) => {
  const layout = await page.locator(".github-toolbar").evaluate((toolbar) => {
    const tabs = toolbar.querySelector(".github-category-tabs");
    const tab = tabs.querySelector("button");
    const search = toolbar.querySelector(".search-field");
    const list = document.querySelector(".github-list");
    const rect = (element) => {
      const { top, bottom, left, right, height } = element.getBoundingClientRect();
      return { top, bottom, left, right, height };
    };
    return { tabs: rect(tabs), tab: rect(tab), search: rect(search),
      toolbarBorder: getComputedStyle(toolbar).borderBottomWidth,
      listBorder: getComputedStyle(list).borderTopWidth };
  });
  assert.equal(layout.toolbarBorder, "0px", "No toolbar divider");
  assert.equal(layout.listBorder, "0px", "No list divider");
  assert.equal(layout.search.height, layout.tab.height, "Search and category tabs have the same height");
  if (stacked) {
    assert.ok(layout.search.top > layout.tabs.bottom, "Search stacks below tabs on mobile");
    assert.ok(Math.abs(layout.search.left - layout.tabs.left) <= 1, "Mobile controls align left");
  } else {
    assert.ok(Math.abs(layout.search.top - layout.tab.top) <= 1, "Desktop controls align at the top");
    assert.ok(Math.abs(layout.search.bottom - layout.tab.bottom) <= 1, "Desktop controls align at the bottom");
    assert.ok(layout.search.left > layout.tabs.right, "Search does not overlap tabs");
  }
};
try {
  await page.goto(process.env.WORKBENCH_UI_URL ?? "http://127.0.0.1:5174/");
  await page.getByLabel("用户名", { exact: true }).waitFor();
  await screenshot("桌面登录");
  await login("member");
  await page.getByRole("navigation").getByRole("button", { name: "资料库", exact: true }).click();
  await page.getByRole("button", { name: "资料助手", exact: true }).click();
  await page.getByRole("button", { name: "粘贴素材", exact: true }).click();
  await page.getByLabel("素材正文", { exact: true }).fill(sourceDocument.content);
  await page.getByLabel("任务要求", { exact: true }).fill("整理资料并生成面经");
  await page.getByRole("button", { name: "运行任务", exact: true }).click();
  await page.getByRole("heading", { name: "整理后的笔记" }).waitFor();
  await screenshot("桌面资料助手");
  await page.getByRole("button", { name: "编辑并存为资料" }).click();
  const note = page.getByRole("dialog");
  assert.match(await note.locator("textarea").inputValue(), /## 摘要/);
  await note.getByRole("button", { name: "保存", exact: true }).click();
  await note.waitFor({ state: "hidden" });
  assert.equal(savedDocuments[0].sourceName, "资料助手");
  await page.getByRole("button", { name: "核对面经草稿" }).click();
  const draftsDialog = page.getByRole("dialog");
  await draftsDialog.getByLabel("问题", { exact: true }).first().fill("修改后的题目");
  await draftsDialog.getByLabel("保存第 2 题", { exact: true }).uncheck();
  await draftsDialog.getByRole("button", { name: "保存所选（1）" }).click();
  await draftsDialog.waitFor({ state: "hidden" });
  assert.equal(savedQuestions.length, 1);
  assert.equal(await page.getByRole("button", { name: "核对面经草稿" }).count(), 0);
  await page.getByRole("button", { name: "资料管理", exact: true }).click();
  await page.getByRole("heading", { name: "整理后的笔记", exact: true }).waitFor();
  await page.getByRole("heading", { name: sourceDocument.title, exact: true }).click();
  await page.getByRole("button", { name: "生成面经", exact: true }).click();
  await draftsDialog.getByText("原文第 1 行").first().waitFor();
  await draftsDialog.getByRole("button", { name: "取消", exact: true }).click();
  await page.getByRole("button", { name: "基于本文提问", exact: true }).click();
  assert.equal(await page.getByLabel("选择资料", { exact: true }).inputValue(), sourceDocument.id);
  await page.getByLabel("问题", { exact: true }).fill("MCP 怎么交换工具描述？");
  await page.getByRole("button", { name: "运行任务", exact: true }).click();
  await page.getByText("基于资料的答案", { exact: true }).waitFor();
  await page.getByText("原文第 1 行", { exact: true }).click();
  await page.getByText(sourceDocument.content, { exact: true }).waitFor({ state: "visible" });
  await page.setViewportSize({ width: 390, height: 844 });
  await screenshot("移动资料问答");
  await page.setViewportSize({ width: 1440, height: 1000 });
  await page.getByRole("navigation").getByRole("button", { name: "GitHub", exact: true }).click();
  await page.getByRole("tab", { name: /^开源/ }).click();
  await page.getByRole("heading", { name: "暂无开源项目", exact: true }).waitFor();
  await checkGithubLayout(false);
  await screenshot("桌面项目布局");
  await page.setViewportSize({ width: 390, height: 844 });
  await checkGithubLayout(true);
  await screenshot("移动项目布局");
  await page.setViewportSize({ width: 1440, height: 1000 });
  await page.getByRole("navigation").getByRole("button", { name: "AI 面经", exact: true }).click();
  const sharedRow = page.locator(".question-card").filter({ hasText: "管理员共享面试题" });
  await sharedRow.waitFor();
  assert.equal(await sharedRow.getByTitle("编辑", { exact: true }).count(), 0);
  assert.equal(await page.locator(".question-card").filter({ hasText: "我的面试题" }).getByTitle("编辑", { exact: true }).count(), 1);
  await page.getByRole("button", { name: "查看面试题：管理员共享面试题", exact: true }).click();
  await page.getByText("格式化答案", { exact: true }).waitFor();
  assert.equal(await page.getByLabel("添加追问", { exact: true }).count(), 0);
  await page.reload();
  await page.getByText("格式化答案", { exact: true }).waitFor();
  await screenshot("桌面共享面经");
  await page.setViewportSize({ width: 390, height: 844 });
  await page.getByRole("button", { name: "退出登录", exact: true }).waitFor({ state: "visible" });
  await screenshot("移动共享面经");
  await page.getByRole("button", { name: "退出登录", exact: true }).click();
  await page.getByLabel("用户名", { exact: true }).waitFor();
  await screenshot("移动登录");
  await login("admin");
  await page.getByRole("button", { name: "用户管理", exact: true }).click();
  await page.getByRole("dialog", { name: "用户管理", exact: true }).waitFor();
  const toggle = page.waitForResponse((response) => response.url().endsWith("/users/2/status"));
  await page.getByRole("checkbox", { name: "启用 member", exact: true }).click();
  await toggle;
  await page.waitForFunction(() => !document.querySelector('[aria-label="启用 member"]').checked);
  assert.equal(users[1].status, "DISABLED");
  await screenshot("移动用户管理");
  await page.setViewportSize({ width: 1440, height: 1000 });
  await screenshot("桌面用户管理");
  assert.deepEqual(errors, []);
  console.log("Browser fixture smoke passed: document assistant, cited answers, note and selected draft saves, desktop/mobile layout, and V2 regression.");
  if (shots) console.log(`Screenshots: ${shots}`);
} finally {
  await browser.close();
}
