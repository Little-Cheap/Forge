import { describe, expect, it } from 'vitest';
import { channelStatusColor, channelStatusLabel, unboundPolicyLabel } from './labels';

describe('channel labels', () => {
  it('maps channel status to Chinese label and color', () => {
    expect(channelStatusLabel('ready')).toBe('已就绪');
    expect(channelStatusColor('incomplete')).toBe('gold');
    expect(channelStatusLabel('custom')).toBe('custom');
    expect(channelStatusLabel(null)).toBe('—');
  });

  it('maps unbound policy labels', () => {
    expect(unboundPolicyLabel('guide')).toContain('引导绑定');
    expect(unboundPolicyLabel('open')).toContain('演示');
  });
});
