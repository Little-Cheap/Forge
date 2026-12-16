import { describe, expect, it } from 'vitest';
import { isRunActive, isRunTerminal, runMockLabel, runStatusLabel } from './runs';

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
