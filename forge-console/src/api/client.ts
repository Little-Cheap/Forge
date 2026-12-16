import { createId } from '@/lib/id';
import type { ApiFieldError } from './types';

const API_BASE = (import.meta.env.VITE_FORGE_API_BASE || '').replace(/\/$/, '');
const CHANNEL_BASE = (import.meta.env.VITE_FORGE_CHANNEL_BASE || '').replace(/\/$/, '');
const CSRF_COOKIE = 'forge_csrf';
const CSRF_HEADER = 'X-CSRF-Token';

/** 会话 Cookie 由后端 HttpOnly 下发；CSRF 使用可读 Cookie + 请求头双提交。 */
export function readCookie(name: string): string | null {
  if (typeof document === 'undefined') {
    return null;
  }
  const prefix = `${name}=`;
  const matched = document.cookie
    .split(';')
    .map((item) => item.trim())
    .find((item) => item.startsWith(prefix));
  return matched ? decodeURIComponent(matched.slice(prefix.length)) : null;
}

/** 认证接口（登录/配置/OIDC）不触发 401 跳转，避免登录页自身被重定向。 */
function shouldNotifyUnauthorized(path: string): boolean {
  return !path.startsWith('/api/v1/auth/');
}

function notifyUnauthorized(path: string): void {
  if (typeof window !== 'undefined' && shouldNotifyUnauthorized(path)) {
    window.dispatchEvent(new CustomEvent('forge:unauthorized', { detail: { path } }));
  }
}

export function buildSessionHeaders(method: string): Record<string, string> {
  const headers: Record<string, string> = {
    'X-Request-Id': `web-${createId()}`,
  };
  if (!['GET', 'HEAD', 'OPTIONS'].includes(method.toUpperCase())) {
    const csrf = readCookie(CSRF_COOKIE);
    if (csrf) {
      headers[CSRF_HEADER] = csrf;
    }
  }
  return headers;
}

interface ProblemPayload {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  code?: string;
  instance?: string;
  traceId?: string;
  errors?: ApiFieldError[];
}

interface ApiErrorParams {
  status: number;
  code: string;
  detail: string;
  title?: string;
  traceId?: string;
  instance?: string;
  errors?: ApiFieldError[];
  network?: boolean;
}

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly detail: string;
  readonly title?: string;
  readonly traceId?: string;
  readonly instance?: string;
  readonly fieldErrors: ApiFieldError[];
  readonly network: boolean;

  constructor(params: ApiErrorParams) {
    super(params.detail);
    this.name = 'ApiError';
    this.status = params.status;
    this.code = params.code;
    this.detail = params.detail;
    this.title = params.title;
    this.traceId = params.traceId;
    this.instance = params.instance;
    this.fieldErrors = params.errors ?? [];
    this.network = params.network ?? false;
  }
}

interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
  body?: unknown;
  signal?: AbortSignal;
  base?: 'api' | 'channel';
  serviceLabel?: string;
}

async function toApiError(response: Response): Promise<ApiError> {
  let payload: ProblemPayload | null = null;
  try {
    const text = await response.text();
    payload = text ? (JSON.parse(text) as ProblemPayload) : null;
  } catch {
    payload = null;
  }
  return new ApiError({
    status: response.status,
    code: payload?.code ?? `HTTP_${response.status}`,
    detail: payload?.detail ?? response.statusText ?? '请求失败',
    title: payload?.title,
    traceId: payload?.traceId,
    instance: payload?.instance,
    errors: payload?.errors,
  });
}

async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const base = options.base === 'channel' ? CHANNEL_BASE : API_BASE;
  const url = `${base}${path}`;
  const method = options.method ?? 'GET';
  const headers: Record<string, string> = {
    Accept: 'application/json',
    ...buildSessionHeaders(method),
    ...(options.body === undefined ? {} : { 'Content-Type': 'application/json' }),
  };

  let response: Response;
  try {
    response = await fetch(url, {
      method,
      headers,
      credentials: 'same-origin',
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
      signal: options.signal,
    });
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') {
      throw error;
    }
    const label = options.serviceLabel ?? 'forge-api';
    throw new ApiError({
      status: 0,
      code: 'NETWORK_ERROR',
      title: '无法连接后端服务',
      detail: `请求 ${url} 未能到达 ${label}。请确认服务已启动（api 默认 8081、channel 默认 8084），或检查 Vite 开发代理。`,
      network: true,
    });
  }

  if (!response.ok) {
    if (response.status === 401) {
      notifyUnauthorized(path);
    }
    throw await toApiError(response);
  }
  if (response.status === 204) {
    return undefined as T;
  }
  const text = await response.text();
  if (!text) {
    return undefined as T;
  }
  return JSON.parse(text) as T;
}

export function apiGet<T>(path: string, signal?: AbortSignal): Promise<T> {
  return request<T>(path, { signal });
}

export function apiPut<T>(path: string, body: unknown): Promise<T> {
  return request<T>(path, { method: 'PUT', body });
}

export function apiPatch<T>(path: string, body: unknown): Promise<T> {
  return request<T>(path, { method: 'PATCH', body });
}

export function apiDelete(path: string): Promise<void> {
  return request<void>(path, { method: 'DELETE' });
}

export function apiPost<T>(path: string, body?: unknown): Promise<T> {
  return request<T>(path, { method: 'POST', body: body ?? {} });
}

export function apiPostForm<T>(path: string, form: FormData): Promise<T> {
  const url = `${API_BASE}${path}`;
  return fetch(url, {
    method: 'POST',
    headers: buildSessionHeaders('POST'),
    credentials: 'same-origin',
    body: form,
  }).then(async (response) => {
    if (!response.ok) {
      if (response.status === 401) {
        notifyUnauthorized(path);
      }
      throw await toApiError(response);
    }
    const text = await response.text();
    return (text ? JSON.parse(text) : undefined) as T;
  });
}

export interface DownloadedFile {
  blob: Blob;
  filename: string;
}

/** 下载 CSV 等二进制响应；错误仍按 RFC 9457 JSON 解析。 */
export async function apiDownload(path: string): Promise<DownloadedFile> {
  const url = `${API_BASE}${path}`;
  let response: Response;
  try {
    response = await fetch(url, {
      headers: buildSessionHeaders('GET'),
      credentials: 'same-origin',
    });
  } catch {
    throw new ApiError({
      status: 0,
      code: 'NETWORK_ERROR',
      title: '无法连接 forge-runtime',
      detail: `请求 ${url} 未能到达运行时服务，请确认 8082 已启动或检查 Vite 代理。`,
      network: true,
    });
  }
  if (!response.ok) {
    if (response.status === 401) {
      notifyUnauthorized(path);
    }
    throw await toApiError(response);
  }
  const disposition = response.headers.get('Content-Disposition') ?? '';
  const matched = /filename="?([^";]+)"?/.exec(disposition);
  return {
    blob: await response.blob(),
    filename: matched?.[1] ?? 'report.csv',
  };
}

/** 触发浏览器下载，返回实际文件名。 */
export function saveDownloadedFile(file: DownloadedFile): string {
  const href = URL.createObjectURL(file.blob);
  const anchor = document.createElement('a');
  anchor.href = href;
  anchor.download = file.filename;
  document.body.appendChild(anchor);
  anchor.click();
  anchor.remove();
  URL.revokeObjectURL(href);
  return file.filename;
}

export interface SseEvent {
  id?: string;
  event: string;
  data: string;
}

/** 解析一段 SSE 文本，返回完整事件与尚未结束的残余片段。 */
export function parseSseBuffer(buffer: string): { events: SseEvent[]; rest: string } {
  const normalized = buffer.replace(/\r\n/g, '\n');
  const blocks = normalized.split('\n\n');
  const rest = blocks.pop() ?? '';
  const events: SseEvent[] = [];
  for (const block of blocks) {
    const parsed = parseSseBlock(block);
    if (parsed) {
      events.push(parsed);
    }
  }
  return { events, rest };
}

function parseSseBlock(block: string): SseEvent | null {
  if (!block.trim()) {
    return null;
  }
  const event: SseEvent = { event: 'message', data: '' };
  const dataLines: string[] = [];
  for (const line of block.split('\n')) {
    if (!line || line.startsWith(':')) {
      continue;
    }
    const separator = line.indexOf(':');
    const field = separator >= 0 ? line.slice(0, separator) : line;
    const value = separator >= 0 ? line.slice(separator + 1).replace(/^ /, '') : '';
    if (field === 'event') {
      event.event = value;
    } else if (field === 'id') {
      event.id = value;
    } else if (field === 'data') {
      dataLines.push(value);
    }
  }
  event.data = dataLines.join('\n');
  return event.data || event.event !== 'message' ? event : null;
}

/** POST + SSE：用于问答流式输出，逐事件回调。 */
export async function apiStream(
  path: string,
  body: unknown,
  onEvent: (event: SseEvent) => void,
  signal?: AbortSignal,
): Promise<void> {
  const url = `${API_BASE}${path}`;
  let response: Response;
  try {
    response = await fetch(url, {
      method: 'POST',
      headers: {
        ...buildSessionHeaders('POST'),
        Accept: 'text/event-stream',
        'Content-Type': 'application/json',
      },
      credentials: 'same-origin',
      body: JSON.stringify(body),
      signal,
    });
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') {
      throw error;
    }
    throw new ApiError({
      status: 0,
      code: 'NETWORK_ERROR',
      title: '无法连接 forge-runtime',
      detail: `请求 ${url} 未能到达运行时服务，请确认 8082 已启动或检查 Vite 代理。`,
      network: true,
    });
  }
  if (!response.ok) {
    if (response.status === 401) {
      notifyUnauthorized(path);
    }
    throw await toApiError(response);
  }
  if (!response.body) {
    throw new ApiError({
      status: response.status,
      code: 'SSE_UNSUPPORTED',
      title: '浏览器不支持流式响应',
      detail: '当前浏览器无法读取响应流，请更换 Chrome/Edge 最新版本。',
    });
  }
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  for (;;) {
    const { done, value } = await reader.read();
    if (done) {
      break;
    }
    buffer += decoder.decode(value, { stream: true });
    const parsed = parseSseBuffer(buffer);
    buffer = parsed.rest;
    parsed.events.forEach(onEvent);
  }
  buffer += decoder.decode();
  if (buffer.trim()) {
    const parsed = parseSseBuffer(`${buffer}\n\n`);
    parsed.events.forEach(onEvent);
  }
}

export function channelGet<T>(path: string, signal?: AbortSignal): Promise<T> {
  return request<T>(path, { base: 'channel', signal, serviceLabel: 'forge-channel-gateway' });
}

export function channelPut<T>(path: string, body: unknown): Promise<T> {
  return request<T>(path, {
    method: 'PUT',
    body,
    base: 'channel',
    serviceLabel: 'forge-channel-gateway',
  });
}

export function channelPost<T>(path: string, body?: unknown): Promise<T> {
  return request<T>(path, {
    method: 'POST',
    body: body ?? {},
    base: 'channel',
    serviceLabel: 'forge-channel-gateway',
  });
}

export function describeApiError(error: unknown): {
  title: string;
  detail: string;
  code?: string;
  traceId?: string;
  status?: number;
  network: boolean;
} {
  if (error instanceof ApiError) {
    return {
      title: error.network ? '后端不可达' : (error.title ?? '请求失败'),
      detail: error.detail,
      code: error.code,
      traceId: error.traceId,
      status: error.status,
      network: error.network,
    };
  }
  return {
    title: '前端异常',
    detail: error instanceof Error ? error.message : String(error),
    network: false,
  };
}
