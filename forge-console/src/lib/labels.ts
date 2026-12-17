export const ROLE_LABELS: Record<string, string> = {
  tenant_owner: '租户所有者',
  tenant_admin: '租户管理员',
  member: '普通成员',
  agent_developer: 'Agent 开发者',
  platform_admin: '平台管理员',
  tool_admin: '工具管理员',
  approver: '审批人',
  operator: '运营操作员',
  service_agent: '服务坐席',
  service_supervisor: '客服主管',
  channel_admin: '渠道管理员',
  auditor: '审计员',
};

export function authMethodLabel(method?: string | null): string {
  if (method === 'oidc') {
    return '企业 SSO';
  }
  if (method === 'local') {
    return '本地账号';
  }
  return method || '会话认证';
}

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
  'channel.account.update': '更新渠道配置',
  'channel.account.selfcheck': '渠道连接自检',
  'channel.account.test': '渠道测试发送',
  'channel.identity.bind': '绑定渠道身份',
  'channel.identity.retry': '重试渠道身份绑定',
  'channel.card.action': '渠道卡片操作',
  'channel.message.received': '接收渠道消息',
  'channel.message.send_failed': '渠道消息发送失败',
  'channel.url.verify': '渠道回调校验',
};

export const AUDIT_RESOURCE_LABELS: Record<string, string> = {
  tenant: '租户',
  feature_flag: '功能开关',
  channel_account: '渠道配置',
  channel_identity: '渠道身份',
  channel_group: '渠道群',
  feishu_event: '飞书事件',
  feishu_message: '飞书消息',
  wecom_event: '企业微信事件',
  wecom_message: '企业微信消息',
  outbound_message: '出站消息',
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

export const CHANNEL_STATUS_LABELS: Record<string, string> = {
  not_configured: '未配置',
  incomplete: '配置不完整',
  ready: '已就绪',
  disabled: '已停用',
  error: '自检异常',
};

export const CHANNEL_STATUS_COLORS: Record<string, string> = {
  not_configured: 'default',
  incomplete: 'gold',
  ready: 'green',
  disabled: 'red',
  error: 'volcano',
};

export const CHANNEL_CHECK_STATUS_LABELS: Record<string, string> = {
  pass: '通过',
  fail: '失败',
  unknown: '未检查',
};

export const UNBOUND_POLICY_LABELS: Record<string, string> = {
  guide: '引导绑定（推荐）',
  public_only: '仅公共知识（需先绑定）',
  open: '开放提问（仅演示）',
};

export function channelStatusLabel(status?: string | null): string {
  return status ? (CHANNEL_STATUS_LABELS[status] ?? status) : '—';
}

export function channelStatusColor(status?: string | null): string {
  return status ? (CHANNEL_STATUS_COLORS[status] ?? 'default') : 'default';
}

export function unboundPolicyLabel(policy?: string | null): string {
  return policy ? (UNBOUND_POLICY_LABELS[policy] ?? policy) : '—';
}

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

export function ticketPriorityLabel(priority?: string | null): string {
  if (!priority) {
    return '—';
  }
  return ({ P0: 'P0 紧急', P1: 'P1 高', P2: 'P2 中', P3: 'P3 低' } as Record<string, string>)[priority] ?? priority;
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

// ---------- P2 报表与看板 ----------

export const FEEDBACK_REASON_LABELS: Record<string, string> = {
  inaccurate: '不准确',
  incomplete: '不完整',
  outdated: '过时',
  irrelevant: '不相关',
  unspecified: '未标注',
};

export const SESSION_CHANNEL_LABELS: Record<string, string> = {
  web: 'Web',
  feishu: '飞书',
};

export const REPORT_FREQUENCY_LABELS: Record<string, string> = {
  daily: '每日',
  weekly: '每周',
};

export const REPORT_RUN_STATUS_LABELS: Record<string, string> = {
  pending: '待执行',
  running: '执行中',
  succeeded: '已送达',
  failed: '失败',
};

export const REPORT_RUN_STATUS_COLORS: Record<string, string> = {
  pending: 'gold',
  running: 'blue',
  succeeded: 'green',
  failed: 'red',
};

export function feedbackReasonLabel(reason?: string | null): string {
  return reason ? (FEEDBACK_REASON_LABELS[reason] ?? reason) : '—';
}

export function sessionChannelLabel(channel?: string | null): string {
  return channel ? (SESSION_CHANNEL_LABELS[channel] ?? channel) : '—';
}

export function reportFrequencyLabel(frequency?: string | null): string {
  return frequency ? (REPORT_FREQUENCY_LABELS[frequency] ?? frequency) : '—';
}

export function reportRunStatusLabel(status?: string | null): string {
  return status ? (REPORT_RUN_STATUS_LABELS[status] ?? status) : '—';
}

export function reportRunStatusColor(status?: string | null): string {
  return status ? (REPORT_RUN_STATUS_COLORS[status] ?? 'default') : 'default';
}
