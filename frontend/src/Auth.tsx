import { createContext, useContext, useEffect, useState, type FormEvent, type ReactNode } from "react";
import { AlertTriangle, Bot, Check, KeyRound, LogOut, Plus, Shield, Users, X } from "lucide-react";
import { api, securityToken } from "./api";

export type User = { id: number; username: string; displayName: string; role: "ADMIN" | "USER"; mustChangePassword: boolean };
export type Owned = { ownership?: { createdBy: number; ownerId: number; creatorName: string; creatorRole: string; canEdit: boolean; canDelete: boolean } };
export const editable = (value: Owned) => value.ownership?.canEdit === true;
export const AuthContext = createContext<{ user: User; logout: () => Promise<void> } | null>(null);
const message = (error: unknown) => error instanceof Error ? error.message : "操作失败";

export function useAuth() {
  const context = useContext(AuthContext);
  if (!context) throw new Error("Missing authentication context");
  return context;
}

export default function AuthBoundary({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<User | null>(null);
  const [ready, setReady] = useState(false);
  const [registration, setRegistration] = useState(false);
  const [bootError, setBootError] = useState("");
  const [revision, setRevision] = useState(0);
  useEffect(() => {
    let cancelled = false;
    void securityToken().then((result) => {
      if (!cancelled) setRegistration(result.registrationEnabled);
      return api<User>("/auth/me").catch(() => null);
    }).then((current) => { if (!cancelled) setUser(current); })
      .catch((error) => { if (!cancelled) setBootError(message(error)); })
      .finally(() => { if (!cancelled) setReady(true); });
    const expired = () => { setUser(null); };
    window.addEventListener("workbench:unauthenticated", expired);
    return () => { cancelled = true; window.removeEventListener("workbench:unauthenticated", expired); };
  }, [revision]);
  const logout = async () => { await api("/auth/logout", { method: "POST" }); setUser(null); };
  if (!ready) return <main className="auth-shell"><p role="status">正在加载工作台...</p></main>;
  if (bootError) return <main className="auth-shell"><div className="auth-panel"><p role="alert">{bootError}</p><button className="secondary-button" onClick={() => { setBootError(""); setReady(false); setRevision((value) => value + 1); }}>重新连接</button></div></main>;
  if (!user) return <Login registration={registration} onLogin={setUser} />;
  return <AuthContext.Provider value={{ user, logout }}>
    {user.mustChangePassword ? <main className="auth-shell"><div className="auth-panel"><h1>修改初始密码</h1><PasswordForm onChanged={() => setUser(null)} /><button className="text-button" onClick={() => void logout()}>退出登录</button></div></main> : children}
  </AuthContext.Provider>;
}

function Login({ registration, onLogin }: { registration: boolean; onLogin: (user: User) => void }) {
  const [register, setRegister] = useState(false);
  const [username, setUsername] = useState("");
  const [displayName, setDisplayName] = useState("");
  const [password, setPassword] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const submit = async (event: FormEvent) => {
    event.preventDefault(); setError(""); setBusy(true);
    try {
      if (register) await api("/auth/register", { method: "POST", body: JSON.stringify({ username, password, displayName }) });
      onLogin(await api<User>("/auth/login", { method: "POST", body: JSON.stringify({ username, password }) }));
    } catch (failure) { setError(message(failure)); }
    finally { setBusy(false); }
  };
  return <main className="auth-shell"><section className="auth-panel">
    <div className="auth-brand"><span className="brand-mark"><Bot size={22} /></span><h1>AI 工作台</h1></div>
    <div className="content-tabs" role="tablist" aria-label="账号入口"><button role="tab" aria-selected={!register} className={!register ? "active" : ""} onClick={() => { setRegister(false); setError(""); }}>登录</button>{registration && <button role="tab" aria-selected={register} className={register ? "active" : ""} onClick={() => { setRegister(true); setError(""); }}>注册</button>}</div>
    <form className="modal-form" onSubmit={(event) => void submit(event)}>
      <label className="field"><span>用户名</span><input autoComplete="username" required pattern="[A-Za-z0-9_]{3,40}" title="3 至 40 位字母、数字或下划线" value={username} onChange={(event) => setUsername(event.target.value)} /></label>
      {register && <label className="field"><span>昵称</span><input required maxLength={80} autoComplete="nickname" value={displayName} onChange={(event) => setDisplayName(event.target.value)} /></label>}
      <label className="field"><span>密码</span><input type="password" autoComplete={register ? "new-password" : "current-password"} required minLength={12} maxLength={72} value={password} onChange={(event) => setPassword(event.target.value)} /></label>
      {error && <div className="alert error" role="alert"><AlertTriangle size={16} />{error}</div>}
      <button className="primary-button auth-submit" disabled={busy}>{busy ? "处理中..." : register ? "注册并登录" : "登录"}</button>
    </form>
  </section></main>;
}

function PasswordForm({ onChanged }: { onChanged: () => void }) {
  const [currentPassword, setCurrent] = useState("");
  const [newPassword, setNext] = useState("");
  const [confirm, setConfirm] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (confirm !== newPassword) { setError("两次新密码不一致"); return; }
    setBusy(true); setError("");
    try { await api("/auth/password", { method: "POST", body: JSON.stringify({ currentPassword, newPassword }) }); onChanged(); }
    catch (failure) { setError(message(failure)); }
    finally { setBusy(false); }
  };
  return <form className="modal-form" onSubmit={(event) => void submit(event)}>
    <label className="field"><span>当前密码</span><input type="password" required autoComplete="current-password" value={currentPassword} onChange={(event) => setCurrent(event.target.value)} /></label>
    <label className="field"><span>新密码</span><input type="password" required minLength={12} maxLength={72} autoComplete="new-password" value={newPassword} onChange={(event) => setNext(event.target.value)} /></label>
    <label className="field"><span>确认新密码</span><input type="password" required autoComplete="new-password" value={confirm} onChange={(event) => setConfirm(event.target.value)} /></label>
    {error && <div className="alert error" role="alert">{error}</div>}
    <button className="primary-button" disabled={busy}><Check size={16} />{busy ? "保存中" : "修改并重新登录"}</button>
  </form>;
}

export function AccountBar() {
  const { user, logout } = useAuth();
  const [panel, setPanel] = useState<"password" | "users" | null>(null);
  const [error, setError] = useState("");
  return <div className="account-bar">
    <div className="account-identity"><Shield size={15} /><strong>{user.displayName}</strong><small>{user.role === "ADMIN" ? "管理员" : "普通用户"}</small></div>
    <div className="row-actions">
      {user.role === "ADMIN" && <button className="icon-button" title="用户管理" aria-label="用户管理" onClick={() => setPanel("users")}><Users size={16} /></button>}
      <button className="icon-button" title="修改密码" aria-label="修改密码" onClick={() => setPanel("password")}><KeyRound size={16} /></button>
      <button className="icon-button" title="退出登录" aria-label="退出登录" onClick={() => void logout().catch((failure) => setError(message(failure)))}><LogOut size={16} /></button>
    </div>
    {error && <p className="inline-error" role="alert">{error}</p>}
    {panel && <div className="modal-backdrop"><section className={`modal ${panel === "users" ? "users-modal" : ""}`} role="dialog" aria-modal="true" aria-label={panel === "password" ? "修改密码" : "用户管理"}>
      <div className="modal-header"><h2>{panel === "password" ? "修改密码" : "用户管理"}</h2><button className="icon-button" aria-label="关闭" onClick={() => setPanel(null)}><X size={17} /></button></div>
      {panel === "password" ? <PasswordForm onChanged={() => window.dispatchEvent(new Event("workbench:unauthenticated"))} /> : <UserManagement />}
    </section></div>}
  </div>;
}

type UserRow = User & { status: "ACTIVE" | "DISABLED"; createdAt: string };
function UserManagement() {
  const [users, setUsers] = useState<UserRow[]>([]);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [adding, setAdding] = useState(false);
  const [username, setUsername] = useState("");
  const [displayName, setName] = useState("");
  const [password, setPassword] = useState("");
  const [role, setRole] = useState("USER");
  const load = () => api<UserRow[]>("/users").then(setUsers);
  useEffect(() => { void load().catch((failure) => setError(message(failure))); }, []);
  const perform = async (action: () => Promise<unknown>) => {
    setBusy(true); setError("");
    try { await action(); await load(); }
    catch (failure) { setError(message(failure)); }
    finally { setBusy(false); }
  };
  return <div className="modal-form">
    <div className="panel-heading"><span>{users.length} 个账号</span><button className="icon-button" title="新增用户" aria-label="新增用户" onClick={() => setAdding(!adding)}><Plus size={16} /></button></div>
    {adding && <form className="modal-form" onSubmit={(event) => { event.preventDefault(); void perform(async () => {
      await api("/users", { method: "POST", body: JSON.stringify({ username, displayName, password, role }) });
      setPassword(""); setUsername(""); setName(""); setAdding(false);
    }); }}>
      <label className="field"><span>用户名</span><input required pattern="[A-Za-z0-9_]{3,40}" value={username} onChange={(event) => setUsername(event.target.value)} /></label>
      <label className="field"><span>昵称</span><input required maxLength={80} value={displayName} onChange={(event) => setName(event.target.value)} /></label>
      <label className="field"><span>初始密码</span><input type="password" required minLength={12} maxLength={72} autoComplete="new-password" value={password} onChange={(event) => setPassword(event.target.value)} /></label>
      <label className="field"><span>角色</span><select value={role} onChange={(event) => setRole(event.target.value)}><option value="USER">普通用户</option><option value="ADMIN">管理员</option></select></label>
      <button className="primary-button" disabled={busy}><Check size={16} />创建账号</button>
    </form>}
    {error && <div className="alert error" role="alert">{error}</div>}
    <div className="user-list">{users.map((user) => <div className="user-row" key={user.id}><div><strong>{user.displayName}</strong><small>{user.username} · {user.role === "ADMIN" ? "管理员" : "普通用户"}</small></div><label className="archive-option"><input type="checkbox" aria-label={`启用 ${user.username}`} checked={user.status === "ACTIVE"} disabled={busy || user.role === "ADMIN"} onChange={() => void perform(() => api(`/users/${user.id}/status`, { method: "PATCH", body: JSON.stringify({ status: user.status === "ACTIVE" ? "DISABLED" : "ACTIVE" }) }))} />启用</label></div>)}</div>
  </div>;
}
