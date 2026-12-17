import { useEffect, useRef, useState, type FormEvent } from "react";
import { FilePlus2, Sparkles } from "lucide-react";
import { api } from "./api";
import MarkdownPreview from "./MarkdownPreview";
import type { FollowUpQuestion } from "./questionFollowUps";

export type AssistantAction = "AUTO" | "ORGANIZE" | "ANSWER" | "INTERVIEW";
export type Citation = { passageId: number; startLine: number; endLine: number; text: string };
export type NoteDraft = { title: string; summary: string; markdown: string };
export type GeneratedQuestion = {
  question: string;
  answer: string;
  detailedAnswer: string;
  difficulty: string;
  followUps?: FollowUpQuestion[];
  citations?: Citation[];
};
export type AssistantDocument = { id: string; title: string; moduleId?: string; tags: { id: string }[] };
type AssistantResult = {
  partialContext: boolean;
  note?: NoteDraft;
  answer?: { markdown: string; insufficientEvidence: boolean; citations: Citation[] };
  questions: GeneratedQuestion[];
};

export function SourceCitations({ citations }: { citations?: Citation[] }) {
  if (!citations?.length) return null;
  return <section className="assistant-citations" aria-label="原文出处">
    {citations.map(({ passageId, startLine, endLine, text }) =>
      <details key={passageId}>
        <summary>原文第 {startLine}{startLine === endLine ? "" : `–${endLine}`} 行</summary>
        <blockquote>{text}</blockquote>
      </details>
    )}
  </section>;
}

export default function DocumentAssistant({ documents, initialDocument, initialAction = "AUTO", onSaveNote, onReviewQuestions }: {
  documents: AssistantDocument[];
  initialDocument?: AssistantDocument;
  initialAction?: AssistantAction;
  onSaveNote: (note: NoteDraft, source?: AssistantDocument) => void;
  onReviewQuestions: (questions: GeneratedQuestion[], source: AssistantDocument | undefined, title: string, onSaved: () => void) => void;
}) {
  const [mode, setMode] = useState<"library" | "paste">(initialDocument || documents.length ? "library" : "paste");
  const [documentId, setDocumentId] = useState(initialDocument?.id ?? "");
  const [action, setAction] = useState(initialAction);
  const [title, setTitle] = useState("");
  const [content, setContent] = useState("");
  const [instruction, setInstruction] = useState("");
  const [pending, setPending] = useState(false);
  const [error, setError] = useState("");
  const [output, setOutput] = useState<{ result: AssistantResult; source?: AssistantDocument; title: string; instruction: string }>();
  const request = useRef<AbortController | null>(null);
  useEffect(() => () => request.current?.abort(), []);
  const source = documents.find((document) => document.id === documentId)
    ?? (initialDocument?.id === documentId ? initialDocument : undefined);
  const ready = (mode === "library" ? !!source : !!content.trim())
    && ((action !== "AUTO" && action !== "ANSWER") || !!instruction.trim());

  const run = async (event: FormEvent) => {
    event.preventDefault();
    if (!ready || request.current) return;
    const controller = new AbortController();
    request.current = controller;
    const selected = mode === "library" ? source : undefined;
    setError("");
    setPending(true);
    try {
      const result = await api<AssistantResult>("/documents/assistant", {
        method: "POST",
        signal: controller.signal,
        body: JSON.stringify({
          action, instruction: instruction.trim(),
          ...(selected ? { documentId: selected.id } : { title: title.trim(), content }),
        }),
      });
      if (!controller.signal.aborted) {
        setOutput({ result, source: selected, title: selected?.title || title.trim() || "粘贴素材", instruction: instruction.trim() });
      }
    } catch (failure) {
      if (!controller.signal.aborted) setError(failure instanceof Error ? failure.message : "资料处理失败");
    } finally {
      if (request.current === controller) request.current = null;
      if (!controller.signal.aborted) setPending(false);
    }
  };

  return <div className="assistant-workspace">
    <form onSubmit={(event) => void run(event)} aria-label="资料任务">
      <fieldset className="assistant-fields" disabled={pending}>
        <div className="segmented assistant-source" role="group" aria-label="资料来源">
          <button type="button" className={mode === "library" ? "active" : ""} aria-pressed={mode === "library"} onClick={() => setMode("library")}>库内资料</button>
          <button type="button" className={mode === "paste" ? "active" : ""} aria-pressed={mode === "paste"} onClick={() => setMode("paste")}>粘贴素材</button>
        </div>
        {mode === "library" ? <label className="field">
          <span>选择资料</span>
          <select aria-label="选择资料" value={documentId} required onChange={(event) => setDocumentId(event.target.value)}>
            <option value="">请选择一份资料</option>
            {initialDocument && !documents.some((document) => document.id === initialDocument.id)
              && <option value={initialDocument.id}>{initialDocument.title}</option>}
            {documents.map((document) => <option key={document.id} value={document.id}>{document.title}</option>)}
          </select>
        </label> : <>
          <label className="field"><span>素材标题 <small>选填</small></span><input value={title} maxLength={240} onChange={(event) => setTitle(event.target.value)} /></label>
          <label className="field"><span>素材正文</span><textarea value={content} required maxLength={60000} rows={8} onChange={(event) => setContent(event.target.value)} /></label>
        </>}
        <label className="field"><span>任务类型</span>
          <select value={action} onChange={(event) => setAction(event.target.value as AssistantAction)}>
            <option value="AUTO">自动识别</option>
            <option value="ORGANIZE">整理资料</option>
            <option value="ANSWER">资料问答</option>
            <option value="INTERVIEW">生成面经</option>
          </select>
        </label>
        <label className="field"><span>{action === "ANSWER" ? "问题" : "任务要求"} {action === "ORGANIZE" || action === "INTERVIEW" ? <small>选填</small> : null}</span>
          <textarea aria-label={action === "ANSWER" ? "问题" : "任务要求"} value={instruction} maxLength={2000} rows={3} required={action === "AUTO" || action === "ANSWER"}
            placeholder={action === "AUTO" ? "例如：整理为复习笔记，再生成三道面试题" : undefined}
            onChange={(event) => setInstruction(event.target.value)} />
        </label>
        <button className="primary-button" disabled={!ready || pending}><Sparkles size={16} />{pending ? "处理中…" : "运行任务"}</button>
      </fieldset>
      {pending && <p className="muted" role="status">正在处理资料，请稍候。</p>}
      {error && <p className="alert error" role="alert">{error}</p>}
    </form>
    {output && <div className="assistant-output" aria-label="处理结果" aria-busy={pending}>
      <div className="panel-heading"><h3>处理结果</h3><span className="muted">{output.title}</span></div>
      {output.result.partialContext && <p className="index-warning">原文较长，本次处理使用了部分片段。</p>}
      {output.result.note && <section className="assistant-result">
        <div className="panel-heading">
          <h4>{output.result.note.title}</h4>
          <button className="secondary-button" disabled={pending} onClick={() => onSaveNote(output.result.note!, output.source)}><FilePlus2 size={15} />编辑并存为资料</button>
        </div>
        <p className="assistant-summary">{output.result.note.summary}</p>
        <MarkdownPreview markdown={output.result.note.markdown} allowExternalContent={false} />
      </section>}
      {output.result.answer && <section className="assistant-result">
        <h4>资料问答</h4>
        <p className="assistant-summary">{output.instruction}</p>
        <MarkdownPreview markdown={output.result.answer.markdown} allowExternalContent={false} />
        <SourceCitations citations={output.result.answer.citations} />
      </section>}
      {output.result.questions.length > 0 && <section className="assistant-result">
        <div className="panel-heading">
          <h4>{output.result.questions.length} 道面经草稿</h4>
          <button className="secondary-button" disabled={pending} onClick={() => onReviewQuestions(
            output.result.questions, output.source, output.title,
            () => setOutput((current) => current === output ? { ...output, result: { ...output.result, questions: [] } } : current),
          )}><Sparkles size={15} />核对面经草稿</button>
        </div>
      </section>}
    </div>}
  </div>;
}
