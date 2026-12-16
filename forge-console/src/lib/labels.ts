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

export const TICKET_STATUS_LABELS: Record<string, string> = {
  pending: '待处理',
  in_progress: '处理中',
  pending_approval: '待审批',
  pending_confirm: '待确认',
  resolved: '已解决',
  closed: '已关闭',
  transferred: '已转出',
};

export const TICKET_STATUS_COLORS: Record<string, string> = {
  pending: 'gold',
  in_progress: 'blue',
  pending_approval: 'purple',
  pending_confirm: 'cyan',
  resolved: 'green',
  closed: 'default',
  transferred: 'default',
};

export const TICKET_PRIORITY_COLORS: Record<string, string> = {
  P0: 'red',
  P1: 'volcano',
  P2: 'gold',
  P3: 'default',
};

export const TICKET_TYPE_LABELS: Record<string, string> = {
  consult: '咨询',
  incident: '故障',
  complaint: '投诉',
  request: '需求',
  other: '其他',
};

export const TICKET_SOURCE_LABELS: Record<string, string> = {
  web_ask: 'Web 问答',
  feishu_dm: '飞书单聊',
  feishu_group: '飞书群聊',
  manual: '手工创建',
};

export const TICKET_EVENT_LABELS: Record<string, string> = {
  created: '创建工单',
  assigned: '指派工单',
  unassigned: '退回队列',
  status_changed: '状态变更',
  commented: '新增评论',
};

export function ticketStatusLabel(status?: string | null): string {
  return status ? (TICKET_STATUS_LABELS[status] ?? status) : '—';
}

export function ticketTypeLabel(type?: string | null): string {
  return type ? (TICKET_TYPE_LABELS[type] ?? type) : '—';
}

export function ticketSourceLabel(source?: string | null): string {
  return source ? (TICKET_SOURCE_LABELS[source] ?? source) : '—';
}

export function ticketEventLabel(type?: string | null): string {
  return type ? (TICKET_EVENT_LABELS[type] ?? type) : '—';
}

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
