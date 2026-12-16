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
  tool: '工具调用',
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

// ---------------------------------------------------------------- 工具调用轨迹

export interface ToolCallTrace {
  id: string;
  name: string;
  arguments: string;
}

export function parseJsonObject(raw: string | null | undefined): Record<string, unknown> | null {
  if (!raw) {
    return null;
  }
  try {
    const value = JSON.parse(raw) as unknown;
    return value && typeof value === 'object' && !Array.isArray(value)
      ? (value as Record<string, unknown>)
      : null;
  } catch {
    return null;
  }
}

export function summarizeValue(value: unknown, max = 160): string {
  if (value === null || value === undefined) {
    return '—';
  }
  const text = typeof value === 'string' ? value : JSON.stringify(value);
  const compact = text.replace(/\s+/g, ' ').trim();
  if (!compact) {
    return '—';
  }
  return compact.length <= max ? compact : `${compact.slice(0, max)}…`;
}

/** 模型步骤输出中的 tool_calls：用于在轨迹里展示“模型请求了哪些工具”。 */
export function stepToolCalls(step: { output: string | null }): ToolCallTrace[] {
  const output = parseJsonObject(step.output);
  const raw = output?.toolCalls;
  if (!Array.isArray(raw)) {
    return [];
  }
  return raw
    .filter((item): item is Record<string, unknown> => item !== null && typeof item === 'object')
    .map((item) => ({
      id: String(item.id ?? ''),
      name: String(item.name ?? ''),
      arguments: typeof item.arguments === 'string' ? item.arguments : JSON.stringify(item.arguments ?? {}),
    }));
}

/** 工具步骤的参数摘要（已脱敏，由运行时写入）。 */
export function stepToolArgumentSummary(step: { input: string | null }): string {
  const input = parseJsonObject(step.input);
  if (!input) {
    return '—';
  }
  if (input.arguments !== undefined) {
    return summarizeValue(input.arguments);
  }
  return summarizeValue(input.rawArguments ?? '—');
}

/** 工具步骤的结果摘要：成功取结果文本，失败取错误码与错误信息。 */
export function stepResultSummary(step: { output: string | null; error: string | null }): string {
  const output = parseJsonObject(step.output);
  if (!output) {
    return step.error ?? '—';
  }
  if (output.text !== undefined && String(output.text).trim()) {
    return summarizeValue(output.text);
  }
  const code = output.errorCode ?? step.error;
  const message = output.error;
  if (code) {
    return message ? `${String(code)}：${String(message)}` : String(code);
  }
  return '—';
}
