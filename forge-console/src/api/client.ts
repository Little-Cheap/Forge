import { getDevIdentity } from '@/lib/devIdentity';
import { createId } from '@/lib/id';
import type { ApiFieldError } from './types';

const API_BASE = (import.meta.env.VITE_FORGE_API_BASE || '').replace(/\/$/, '');
const CHANNEL_BASE = (import.meta.env.VITE_FORGE_CHANNEL_BASE || '').replace(/\/$/, '');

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

/** 开发态身份：后端 forge.auth.mode=dev 时从这三个请求头解析租户与角色。 */
export function buildDevHeaders(): Record<string, string> {
  const identity = getDevIdentity();
  return {
    'X-Forge-Tenant': identity.tenantId,
    'X-Forge-User': identity.userId,
    'X-Forge-Roles': identity.roles,
    'X-Request-Id': `web-${createId()}`,
  };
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
  const headers: Record<string, string> = {
    Accept: 'application/json',
    ...buildDevHeaders(),
    ...(options.body === undefined ? {} : { 'Content-Type': 'application/json' }),
  };

  let response: Response;
  try {
    response = await fetch(url, {
      method: options.method ?? 'GET',
      headers,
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

export function channelGet<T>(path: string, signal?: AbortSignal): Promise<T> {
  return request<T>(path, { base: 'channel', signal, serviceLabel: 'forge-channel-gateway' });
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
