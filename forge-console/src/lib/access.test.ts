import { describe, expect, it } from 'vitest';
import type { MeResponse } from '@/api/types';
import { hasAnyRole, safeReturnTo } from './access';

describe('safeReturnTo', () => {
  it('允许站内绝对路径及查询参数', () => {
    expect(safeReturnTo('/apps/app-1?tab=versions')).toBe('/apps/app-1?tab=versions');
  });

  it.each([
    'https://evil.example',
    '//evil.example',
    '/\\evil.example',
    'evil.example',
    '',
    null,
    undefined,
  ])(
    '拒绝非站内地址 %s',
    (value) => {
      expect(safeReturnTo(value)).toBe('/ask');
    },
  );
});

describe('hasAnyRole', () => {
  it('匹配当前用户角色，缺少身份时拒绝', () => {
    const me = { roles: ['auditor'] } as MeResponse;
    expect(hasAnyRole(me, ['tenant_admin', 'auditor'])).toBe(true);
    expect(hasAnyRole(me, ['channel_admin'])).toBe(false);
    expect(hasAnyRole(undefined, ['auditor'])).toBe(false);
  });
});
