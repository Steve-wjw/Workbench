const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");
const { buildSync } = require("esbuild");
const React = require("react");
const { renderToStaticMarkup } = require("react-dom/server");
const root = path.resolve(__dirname, "..", "src");
function load(file, exports) {
  const bundle = buildSync({
    stdin: { contents: `${readFileSync(path.join(root, file), "utf8")}\n${exports}`, resolveDir: root, loader: "tsx" },
    bundle: true, write: false, format: "cjs", platform: "node", external: ["react"], define: { "import.meta.env": "{}" },
  });
  const module = { exports: {} };
  vm.runInNewContext(bundle.outputFiles[0].text, { module, exports: module.exports, require, React });
  return module.exports;
}
const { QuestionDetail, DocumentsPage, TagsPage, ModulesPage } = load("App.tsx", "export { QuestionDetail, DocumentsPage, TagsPage, ModulesPage };");
const { GithubProjectRow, GithubDetail } = load("GithubProjects.tsx", "export { GithubProjectRow, GithubDetail };");
const render = (component, props) => renderToStaticMarkup(React.createElement(component, props));
const noop = () => {};
const ownership = (canEdit) => ({ createdBy: 1, ownerId: 1, creatorName: "Admin", creatorRole: "ADMIN", canEdit, canDelete: canEdit });
const question = { id: "1", question: "Q", answer: "**Answer**", tags: [], difficulty: "EASY", masteryStatus: "NOT_STARTED", sourceType: "MANUAL", followUpQuestions: '{"version":1,"items":[{"question":"Follow-up","answer":"Answer"}]}' };
test("shared interview questions render answers and follow-ups without mutation controls", () => {
  const html = render(QuestionDetail, { question: { ...question, ownership: ownership(false) }, onBack: noop, onEdit: noop, onDelete: noop, onSaveFollowUps: noop });
  assert.match(html, /<strong>Answer<\/strong>|Follow-up/);
  assert.doesNotMatch(html, /title="删除面试题"|aria-label="添加追问"|aria-label="编辑追问|aria-label="删除追问/);
});
test("owned interview questions retain all original mutation controls", () => {
  const html = render(QuestionDetail, { question: { ...question, ownership: ownership(true) } });
  assert.match(html, /aria-label="添加追问"/);
  assert.match(html, /title="删除面试题"/);
});
test("missing permission metadata fails closed", () => {
  const html = render(QuestionDetail, { question });
  assert.doesNotMatch(html, /aria-label="添加追问"|title="删除面试题"/);
});
test("shared documents hide edit and delete while retaining navigation", () => {
  const html = render(DocumentsPage, { documents: [{ id: "doc", title: "Shared", content: "Body", status: "INDEXED", tags: [], ownership: ownership(false) }], selected: null });
  assert.match(html, /Shared/);
  assert.doesNotMatch(html, /title="编辑"|title="删除资料"/);
});
test("classification management only exposes actions on editable rows", () => {
  const tags = render(TagsPage, { tags: [{ id: "tag", name: "Shared", usageCount: 0, ownership: ownership(false) }] });
  const modules = render(ModulesPage, { modules: [{ id: "module", name: "Shared", status: "ACTIVE", ownership: ownership(false) }] });
  assert.doesNotMatch(tags, /title="编辑标签"|title="删除标签"/);
  assert.doesNotMatch(modules, /title="编辑模块"|title="删除模块"/);
});
test("shared GitHub rows and details expose links but no sync, edit or delete", () => {
  const project = { id: "1", fullName: "test/project", repositoryUrl: "https://github.com/test/project", category: "LEARNING", topics: [], notes: "**Note**", syncStatus: "SUCCESS", ownership: ownership(false) };
  for (const component of [GithubProjectRow, GithubDetail]) {
    const html = render(component, { project, busy: false });
    assert.match(html, /href="https:\/\/github.com\/test\/project"/);
    assert.doesNotMatch(html, /title="同步概况"|title="编辑项目"|title="删除项目"|title="编辑"|title="删除"/);
  }
});
