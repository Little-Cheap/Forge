import { describe, expect, it } from 'vitest';
import {
  isRunActive,
  isRunTerminal,
  parseJsonObject,
  runMockLabel,
  runStatusLabel,
  stepResultSummary,
  stepToolArgumentSummary,
  stepToolCalls,
} from './runs';

describe('runs labels', () => {
  it('maps run statuses', () => {
    expect(runStatusLabel('queued')).toBe('排队中');
    expect(runStatusLabel('succeeded')).toBe('成功');
    expect(runStatusLabel('unknown')).toBe('unknown');
  });

  it('distinguishes active and terminal states', () => {
    expect(isRunActive('running')).toBe(true);
    expect(isRunActive('succeeded')).toBe(false);
    expect(isRunTerminal('failed')).toBe(true);
    expect(isRunTerminal('queued')).toBe(false);
  });

  it('marks mock runs explicitly', () => {
    expect(runMockLabel(true)).toContain('Mock');
    expect(runMockLabel(false)).toBe('真实模型');
  });
});

describe('tool call trace', () => {
  it('extracts tool_calls from a model step output', () => {
    const step = {
      output:
        '{"text":"","toolCalls":[{"id":"call_1","name":"mcp.crm.echo","arguments":"{\\"message\\":\\"hi\\"}"}]}',
    };
    const calls = stepToolCalls(step);
    expect(calls).toHaveLength(1);
    expect(calls[0].name).toBe('mcp.crm.echo');
    expect(calls[0].arguments).toContain('hi');
  });

  it('summarizes tool arguments and results', () => {
    const step = {
      input: '{"toolRef":"mcp.crm.echo","arguments":{"message":"13800138000"}}',
      output: '{"ok":true,"status":"succeeded","text":"已回显内容"}',
      error: null,
    };
    expect(stepToolArgumentSummary(step)).toContain('13800138000');
    expect(stepResultSummary(step)).toContain('已回显内容');
  });

  it('falls back to error code when tool failed', () => {
    const step = {
      input: '{"toolRef":"mcp.crm.create_ticket","arguments":{}}',
      output: '{"ok":false,"errorCode":"APPROVAL_REJECTED","error":"人工审批未通过或已超时"}',
      error: null,
    };
    expect(stepResultSummary(step)).toContain('APPROVAL_REJECTED');
  });

  it('tolerates malformed json', () => {
    expect(parseJsonObject('not-json')).toBeNull();
    expect(stepToolCalls({ output: null })).toEqual([]);
  });
});
