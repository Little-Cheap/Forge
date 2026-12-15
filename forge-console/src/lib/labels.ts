export const ROLE_LABELS: Record<string, string> = {
  tenant_admin: '租户管理员',
  agent_developer: 'Agent 开发者',
  platform_admin: '平台管理员',
  auditor: '审计员',
  channel_admin: '渠道管理员',
  service_agent: '客服坐席',
  service_supervisor: '客服主管',
};

export const TENANT_STATUS_LABELS: Record<string, string> = {
  active: '启用',
  suspended: '停用',
  deleted: '已删除',
};

export const AUDIT_RESULT_LABELS: Record<string, string> = {
  success: '成功',
  denied: '已拒绝',
  error: '失败',
};

export const AUDIT_ACTION_LABELS: Record<string, string> = {
  'tenant.update': '更新租户信息',
  'feature.flag.update': '更新功能开关',
  'feature.flag.delete': '删除功能开关',
};

export const AUDIT_RESOURCE_LABELS: Record<string, string> = {
  tenant: '租户',
  feature_flag: '功能开关',
};

export function roleLabel(role: string): string {
  return ROLE_LABELS[role] ?? role;
}

export function tenantStatusLabel(status?: string | null): string {
  return status ? (TENANT_STATUS_LABELS[status] ?? status) : '—';
}

export function auditResultLabel(result?: string | null): string {
  return result ? (AUDIT_RESULT_LABELS[result] ?? result) : '—';
}

export function auditActionLabel(action?: string | null): string {
  return action ? (AUDIT_ACTION_LABELS[action] ?? action) : '—';
}

export function auditResourceLabel(resourceType?: string | null): string {
  return resourceType ? (AUDIT_RESOURCE_LABELS[resourceType] ?? resourceType) : '—';
}
