export const RUN_STATUS_LABELS: Record<string, string> = {
  queued: '排队中',
  running: '执行中',
  waiting_approval: '等待审批',
  waiting_input: '等待输入',
  succeeded: '成功',
  failed: '失败',
  canceled: '已取消',
  expired: '已过期',
  skipped: '已跳过',
};

export const RUN_STATUS_COLORS: Record<string, string> = {
  queued: 'gold',
  running: 'blue',
  waiting_approval: 'orange',
  waiting_input: 'orange',
  succeeded: 'green',
  failed: 'red',
  canceled: 'default',
  expired: 'default',
  skipped: 'default',
};

export const RUN_STEP_TYPE_LABELS: Record<string, string> = {
  plan: '任务拆解',
  model: '模型调用',
  knowledge: '知识检索',
  delegation: '子任务分派',
  synthesis: '结果汇总',
};

export function runStatusLabel(status?: string | null): string {
  return status ? (RUN_STATUS_LABELS[status] ?? status) : '—';
}

export function runStatusColor(status?: string | null): string {
  return status ? (RUN_STATUS_COLORS[status] ?? 'default') : 'default';
}

export function runStepTypeLabel(type?: string | null): string {
  return type ? (RUN_STEP_TYPE_LABELS[type] ?? type) : '—';
}

/** 非终态需要轮询；终态可续跑。 */
export function isRunActive(status?: string | null): boolean {
  return status === 'queued' || status === 'running' || status === 'waiting_approval'
    || status === 'waiting_input';
}

export function isRunTerminal(status?: string | null): boolean {
  return status === 'succeeded' || status === 'failed' || status === 'canceled'
    || status === 'expired';
}

export function runMockLabel(mock: boolean | undefined): string {
  return mock ? 'Mock 模型（未配置真实模型密钥）' : '真实模型';
}
