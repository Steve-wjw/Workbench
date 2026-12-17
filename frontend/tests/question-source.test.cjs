const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { test } = require("node:test");
const vm = require("node:vm");
const { buildSync } = require("esbuild");
const React = require("react");
const { renderToStaticMarkup } = require("react-dom/server");

const root = path.resolve(__dirname, "..");
const result = buildSync({
  stdin: {
    contents: `${readFileSync(path.join(root, "src/App.tsx"), "utf8")}\nexport { QuestionModal, GeneratedQuestionsModal, QuestionsPage };`,
    resolveDir: path.join(root, "src"), loader: "tsx",
  },
  bundle: true, write: false, platform: "node", format: "cjs",
  external: ["react"], define: { "import.meta.env": "{}" },
});

// Exercise the real save handlers with initial hook values, without a DOM or live API.
function loadModals() {
  const requests = [];
  const states = [];
  let cursor = 0;
  const hookReact = { ...React, useMemo: (factory) => factory(), useState: (value) => {
    const index = cursor++;
    if (!(index in states)) states[index] = typeof value === "function" ? value() : value;
    return [states[index], (next) => { states[index] = typeof next === "function" ? next(states[index]) : next; }];
  } };
  const module = { exports: {} };
  vm.runInNewContext(result.outputFiles[0].text, {
    module, exports: module.exports, React: hookReact, FormData, Headers,
    require: (name) => name === "react" ? hookReact : require(name),
    fetch: async (url, options) => {
      if (url.endsWith("/auth/csrf")) return { ok: true, json: async () => ({ token: "test", headerName: "X-XSRF-TOKEN" }) };
      requests.push({ url, method: options.method, body: JSON.parse(options.body) });
      return { ok: true, status: 201, json: async () => ({}) };
    },
  });
  const render = (component, props) => {
    cursor = 0;
    return component(props);
  };
  return { ...module.exports, requests, render, renderQuestions: (props) => render(module.exports.QuestionsPage, props) };
}

function findElement(element, predicate) {
  if (!React.isValidElement(element)) return undefined;
  if (predicate(element)) return element;
  for (const child of React.Children.toArray(element.props.children)) {
    const match = findElement(child, predicate);
    if (match) return match;
  }
}

const noop = () => {};
test("manual creation sends MANUAL and editing omits the source field", async () => {
  for (const value of ["new", {
    id: "42", question: "Question", answer: "Answer", tags: [],
    difficulty: "EASY", masteryStatus: "NOT_STARTED", sourceType: "DOCUMENT",
  }]) {
    const { QuestionModal, requests } = loadModals();
    let saved = false;
    const element = QuestionModal({
      value, modules: [], tags: [], onCreateModule: noop, onCreateTag: noop,
      onClose: noop, onSaved: async () => { saved = true; },
    });
    findElement(element, (node) => node.type === "form").props.onSubmit({ preventDefault: noop });
    await new Promise(setImmediate);
    assert.equal(saved, true);
    assert.equal(requests.length, 1);
    if (value === "new") {
      assert.equal(requests[0].method, "POST");
      assert.equal(requests[0].body.sourceType, "MANUAL");
    } else {
      assert.equal(requests[0].method, "PATCH");
      assert.ok(requests[0].url.endsWith("/interview-questions/42"));
      assert.equal(Object.hasOwn(requests[0].body, "sourceType"), false);
    }
  }
});

test("only selected and edited document drafts are sent in a single batch with follow-ups", async () => {
  const { GeneratedQuestionsModal, requests, render } = loadModals();
  let saved = false;
  const props = {
    document: { title: "Agent", moduleId: "module-1", tags: [{ id: "tag-1" }] },
    questions: [
      { question: "First", answer: "Answer", difficulty: "EASY", followUps: [{ question: "Why?", answer: "**Because**" }] },
      { question: "Second", answer: "Answer", difficulty: "MEDIUM" },
    ],
    onClose: noop, onSaved: async () => { saved = true; },
  };
  const element = render(GeneratedQuestionsModal, props);
  findElement(element, (node) => node.type === "textarea" && node.props.value === "First")
    .props.onChange({ target: { value: "Edited first" } });
  const checkboxes = [];
  findElement(element, (node) => {
    if (node.type === "input" && node.props.type === "checkbox") checkboxes.push(node);
    return false;
  });
  checkboxes[1].props.onChange({ target: { checked: false } });
  findElement(render(GeneratedQuestionsModal, props), (node) => node.type === "button" && node.props.className === "primary-button").props.onClick();
  await new Promise(setImmediate);
  assert.equal(saved, true);
  assert.equal(requests.length, 1);
  const [request] = requests;
  assert.equal(request.method, "POST");
  assert.ok(request.url.endsWith("/interview-questions/batch"));
  assert.equal(request.body.questions.length, 1);
  const [question] = request.body.questions;
  assert.equal(question.question, "Edited first");
  assert.equal(question.sourceType, "DOCUMENT");
  assert.equal(question.moduleId, "module-1");
  assert.deepEqual(question.tagIds, ["tag-1"]);
  assert.deepEqual(JSON.parse(question.followUpQuestions).items, props.questions[0].followUps);
});

const questionProps = {
  modules: [], tags: [], selected: null, onSelect: noop, onNew: noop, onEdit: noop,
  onDelete: noop, onSaveFollowUps: noop,
  questions: [
    { id: "1", question: "Manual question", answer: "Answer", sourceType: "MANUAL", difficulty: "EASY", masteryStatus: "NOT_STARTED", tags: [] },
    { id: "2", question: "Generated question", answer: "Answer", sourceType: "DOCUMENT", difficulty: "MEDIUM", masteryStatus: "NOT_STARTED", tags: [] },
    { id: "3", question: "Legacy question", answer: "Answer", difficulty: "EASY", masteryStatus: "NOT_STARTED", tags: [] },
    { id: "4", question: "Null source question", answer: "Answer", sourceType: null, difficulty: "EASY", masteryStatus: "NOT_STARTED", tags: [] },
  ],
};

test("source filter offers all sources and preserves the default unfiltered list", () => {
  const { renderQuestions } = loadModals();
  const element = renderQuestions(questionProps);
  const source = findElement(element, (node) => node.type === "select" && node.props["aria-label"] === "面经来源");
  assert.ok(source);
  assert.equal(source.props.value, "");
  assert.deepEqual(React.Children.toArray(source.props.children).map((option) => option.props.value), ["", "MANUAL", "DOCUMENT"]);
  const html = renderToStaticMarkup(element);
  for (const question of questionProps.questions) assert.ok(html.includes(question.question));
});

test("source filter defaults legacy records to manual and can be cleared", () => {
  const { renderQuestions } = loadModals();
  const selectSource = (value) => {
    const element = renderQuestions(questionProps);
    findElement(element, (node) => node.type === "select" && node.props["aria-label"] === "面经来源").props.onChange({ target: { value } });
    return renderToStaticMarkup(renderQuestions(questionProps));
  };
  const manual = selectSource("MANUAL");
  for (const title of ["Manual question", "Legacy question", "Null source question"]) assert.ok(manual.includes(title));
  assert.ok(!manual.includes("Generated question"));
  const generated = selectSource("DOCUMENT");
  assert.ok(generated.includes("Generated question"));
  for (const title of ["Manual question", "Legacy question", "Null source question"]) assert.ok(!generated.includes(title));
  const all = selectSource("");
  for (const question of questionProps.questions) assert.ok(all.includes(question.question));
});

test("source filter combines with existing difficulty and keyword filters", () => {
  const { renderQuestions } = loadModals();
  let element = renderQuestions(questionProps);
  findElement(element, (node) => node.type === "select" && node.props["aria-label"] === "面经来源").props.onChange({ target: { value: "DOCUMENT" } });
  element = renderQuestions(questionProps);
  findElement(element, (node) => node.type === "select" && React.Children.toArray(node.props.children).some((option) => option.props.value === "EASY")).props.onChange({ target: { value: "EASY" } });
  assert.match(renderToStaticMarkup(renderQuestions(questionProps)), /没有匹配的面试题/);
  element = renderQuestions(questionProps);
  findElement(element, (node) => node.type === "select" && React.Children.toArray(node.props.children).some((option) => option.props.value === "EASY")).props.onChange({ target: { value: "" } });
  element = renderQuestions(questionProps);
  findElement(element, (node) => node.type === "input" && node.props.placeholder === "搜索问题、答案或追问").props.onChange({ target: { value: "Manual" } });
  assert.match(renderToStaticMarkup(renderQuestions(questionProps)), /没有匹配的面试题/);
});
