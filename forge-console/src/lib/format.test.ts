import { describe, expect, it } from 'vitest';
import { formatDateTime, prettyJson, shortId } from './format';

describe('format helpers', () => {
  it('空值统一显示为破折号', () => {
    expect(formatDateTime(null)).toBe('—');
    expect(shortId(undefined)).toBe('—');
  });

  it('短 ID 截断后保留省略号', () => {
    expect(shortId('018f0000-0000-7000-8000-000000000001', 8)).toBe('018f0000…');
  });

  it('JSON 以两空格缩进输出', () => {
    expect(prettyJson({ enabled: true })).toBe('{\n  "enabled": true\n}');
  });
});
