const API_BASE_URL = import.meta.env.VITE_API_BASE_URL ?? "http://localhost:8080/api/v1";

let csrf: Promise<{ token: string; headerName: string; registrationEnabled: boolean }> | undefined;

async function request(path: string, options?: RequestInit): Promise<Response> {
  try {
    return await fetch(`${API_BASE_URL}${path}`, { ...options, credentials: "include" });
  } catch (error) {
    if (error instanceof Error && error.name === "AbortError") throw error;
    throw new Error("无法连接后端服务，请检查 Java 服务是否启动成功；首次升级 V2 需配置管理员初始密码。");
  }
}

export function securityToken() {
  csrf ??= request("/auth/csrf")
    .then(async (response) => {
      if (!response.ok) throw new Error("无法获取安全令牌");
      return response.json() as Promise<{ token: string; headerName: string; registrationEnabled: boolean }>;
    }).catch((error) => { csrf = undefined; throw error; });
  return csrf;
}

/** 调用 Java API；业务页面共用相同的请求与错误处理。 */
export async function api<T>(path: string, options?: RequestInit): Promise<T> {
  const headers = new Headers(options?.headers);
  if (!(options?.body instanceof FormData)) headers.set("Content-Type", "application/json");
  if (!["GET", "HEAD", "OPTIONS"].includes(options?.method?.toUpperCase() ?? "GET")) {
    const token = await securityToken();
    headers.set(token.headerName, token.token);
  }
  const response = await request(path, { ...options, headers });
  if (!response.ok) {
    const error = await response.json().catch(() => ({ message: "请求失败" }));
    if (response.status === 401 && path !== "/auth/login" && path !== "/auth/me") {
      window.dispatchEvent(new Event("workbench:unauthenticated"));
    }
    if (response.status === 403) {
      csrf = undefined;
      if (error.code === "PASSWORD_CHANGE_REQUIRED") window.dispatchEvent(new Event("workbench:unauthenticated"));
    }
    throw new Error(error.message ?? "请求失败");
  }
  if (["/auth/login", "/auth/logout", "/auth/password"].includes(path)) csrf = undefined;
  if (response.status === 204) return undefined as T;
  return response.json() as Promise<T>;
}
