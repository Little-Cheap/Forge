import type { MeResponse } from '@/api/types';

export const TENANT_ADMIN_ROLES = ['tenant_owner', 'tenant_admin'] as const;
export const CHANNEL_ADMIN_ROLES = [...TENANT_ADMIN_ROLES, 'channel_admin'] as const;
export const AUDIT_READER_ROLES = [...TENANT_ADMIN_ROLES, 'auditor'] as const;

export function hasAnyRole(
  me: MeResponse | undefined,
  allowedRoles: readonly string[],
): boolean {
  return Boolean(me?.roles.some((role) => allowedRoles.includes(role)));
}

/** 仅接受应用内绝对路径，拒绝 // 开头的协议相对地址与站外跳转。 */
export function safeReturnTo(value: unknown, fallback = '/ask'): string {
  if (
    typeof value !== 'string' ||
    !value.startsWith('/') ||
    value.startsWith('//') ||
    value.includes('\\')
  ) {
    return fallback;
  }
  return value;
}
