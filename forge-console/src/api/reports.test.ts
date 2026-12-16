import { describe, expect, it } from 'vitest';
import { buildQualityPath, buildReportExportPath, buildReportQueryPath } from './queries';

describe('report query paths', () => {
  it('omits empty quality filters', () => {
    expect(buildQualityPath({})).toBe('/api/v1/analytics/quality');
    expect(buildQualityPath({ from: '2026-12-01', channel: 'feishu' })).toBe(
      '/api/v1/analytics/quality?from=2026-12-01&channel=feishu',
    );
  });

  it('keeps pagination only on query path', () => {
    const path = buildReportQueryPath({
      templateKey: 'ticket_detail',
      from: '2026-12-01',
      to: '2026-12-15',
      status: 'resolved',
      page: 2,
      pageSize: 20,
    });
    expect(path).toContain('templateKey=ticket_detail');
    expect(path).toContain('status=resolved');
    expect(path).toContain('page=2');
    expect(path).toContain('pageSize=20');
  });

  it('export path never carries page params', () => {
    const path = buildReportExportPath({
      templateKey: 'quality_overview',
      from: '2026-12-01',
      to: '2026-12-15',
    });
    expect(path).not.toContain('page=');
    expect(path).toContain('templateKey=quality_overview');
  });
});
