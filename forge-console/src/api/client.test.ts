import { afterEach, describe, expect, it, vi } from 'vitest';
import { apiGet, ApiError, buildDevHeaders } from './client';
import { resetDevIdentity, setDevIdentity } from '@/lib/devIdentity';

afterEach(() => {
  vi.unstubAllGlobals();
  resetDevIdentity();
});

describe('buildDevHeaders', () => {
  it('默认携带种子租户、用户与角色', () => {
    const headers = buildDevHeaders();
    expect(headers['X-Forge-Tenant']).toBe('018f0000-0000-7000-8000-000000000001');
    expect(headers['X-Forge-User']).toBe('018f0000-0000-7000-8000-000000000101');
    expect(headers['X-Forge-Roles']).toBe('tenant_admin,agent_developer');
    expect(headers['X-Request-Id']).toMatch(/^web-/);
  });

  it('切换身份后请求头同步变化，并清理角色空白', () => {
    setDevIdentity({
      tenantId: '018f0000-0000-7000-8000-000000000002',
      userId: '018f0000-0000-7000-8000-000000000202',
      roles: ' auditor , service_agent ',
    });
    const headers = buildDevHeaders();
    expect(headers['X-Forge-Tenant']).toBe('018f0000-0000-7000-8000-000000000002');
    expect(headers['X-Forge-Roles']).toBe('auditor,service_agent');
  });
});

describe('apiGet', () => {
  it('携带 X-Forge-* 请求头调用真实路径', async () => {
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
    const headers = init.headers as Record<string, string>;
    expect(headers['X-Forge-Tenant']).toBe('018f0000-0000-7000-8000-000000000001');
    expect(headers['X-Forge-User']).toBe('018f0000-0000-7000-8000-000000000101');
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
});
