import { afterEach, describe, expect, it, vi } from 'vitest';
import { apiGet, ApiError, buildSessionHeaders, readCookie } from './client';

afterEach(() => {
  vi.unstubAllGlobals();
  document.cookie = 'forge_csrf=; Max-Age=0; Path=/';
});

describe('readCookie', () => {
  it('读取后端下发的 CSRF Cookie', () => {
    document.cookie = 'forge_csrf=csrf-token-1; Path=/';
    expect(readCookie('forge_csrf')).toBe('csrf-token-1');
    expect(readCookie('missing')).toBeNull();
  });
});

describe('buildSessionHeaders', () => {
  it('写请求携带 CSRF 头与请求关联 ID，不再发送 X-Forge 身份头', () => {
    document.cookie = 'forge_csrf=csrf-token-1; Path=/';
    const headers = buildSessionHeaders('POST');
    expect(headers['X-CSRF-Token']).toBe('csrf-token-1');
    expect(headers['X-Request-Id']).toMatch(/^web-/);
    expect(headers['X-Forge-Tenant']).toBeUndefined();
    expect(headers['X-Forge-User']).toBeUndefined();
    expect(headers['X-Forge-Roles']).toBeUndefined();
  });

  it('只读请求不携带 CSRF 头', () => {
    document.cookie = 'forge_csrf=csrf-token-1; Path=/';
    expect(buildSessionHeaders('GET')['X-CSRF-Token']).toBeUndefined();
  });
});

describe('apiGet', () => {
  it('使用同源 Cookie 调用真实路径', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ items: [], nextPageToken: null, total: null }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );
    vi.stubGlobal('fetch', fetchMock);

    await apiGet('/api/v1/feature-flags');

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/v1/feature-flags');
    expect(init.credentials).toBe('same-origin');
    const headers = init.headers as Record<string, string>;
    expect(headers['X-Forge-Tenant']).toBeUndefined();
    expect(headers['X-Request-Id']).toMatch(/^web-/);
  });

  it('把 RFC 9457 错误转成 ApiError', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        new Response(
          JSON.stringify({
            type: 'https://forge.example.com/errors/not-found',
            title: 'Not found',
            status: 404,
            detail: '租户不存在',
            code: 'TENANT_NOT_FOUND',
            traceId: 'trace-1',
            errors: [],
          }),
          { status: 404, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    );

    await expect(apiGet('/api/v1/tenants/missing')).rejects.toMatchObject({
      status: 404,
      code: 'TENANT_NOT_FOUND',
      detail: '租户不存在',
      traceId: 'trace-1',
    } satisfies Partial<ApiError>);
  });

  it('不在认证接口上派发未登录事件', async () => {
    const listener = vi.fn();
    window.addEventListener('forge:unauthorized', listener);
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(new Response('{}', { status: 401 })),
    );
    await expect(apiGet('/api/v1/auth/session')).rejects.toBeInstanceOf(ApiError);
    expect(listener).not.toHaveBeenCalled();
    window.removeEventListener('forge:unauthorized', listener);
  });

  it('业务接口 401 派发未登录事件', async () => {
    const listener = vi.fn();
    window.addEventListener('forge:unauthorized', listener);
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(new Response('{}', { status: 401 })),
    );
    await expect(apiGet('/api/v1/me')).rejects.toBeInstanceOf(ApiError);
    expect(listener).toHaveBeenCalledTimes(1);
    window.removeEventListener('forge:unauthorized', listener);
  });
});
