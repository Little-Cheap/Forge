import { describe, expect, it } from 'vitest';
import type { AppSpecDocument } from '@/api/types';
import {
  DEPLOYMENT_STATUS_LABELS,
  pageTypeLabel,
  specSummary,
  triggerSummary,
  triggerTypeLabel,
} from './apps';

const spec: AppSpecDocument = {
  apiVersion: 'forge/v1',
  kind: 'App',
  metadata: { key: 'sales-copilot', name: '销售助手' },
  spec: {
    pages: [
      { key: 'main', type: 'chat', title: '销售问答', config: {} },
      { key: 'form', type: 'form', title: '线索收集', config: {} },
    ],
    permissions: { visibility: 'roles', roles: ['sales_rep'], allowAnonymous: false },
    triggers: [],
    environments: ['dev', 'prod'],
  },
};

describe('app helpers', () => {
  it('maps page and trigger types to Chinese labels', () => {
    expect(pageTypeLabel('chat')).toBe('问答');
    expect(pageTypeLabel('form')).toBe('表单');
    expect(pageTypeLabel('ticket')).toBe('工单入口');
    expect(triggerTypeLabel('webhook')).toBe('Webhook');
    expect(triggerTypeLabel('schedule')).toBe('定时');
    expect(pageTypeLabel('dashboard')).toBe('dashboard');
  });

  it('summarizes pages, visibility, roles and environments', () => {
    const summary = specSummary(spec);
    expect(summary.pages).toBe('销售问答(问答)、线索收集(表单)');
    expect(summary.visibility).toBe('指定角色');
    expect(summary.roles).toBe('sales_rep');
    expect(summary.environments).toBe('dev、prod');
  });

  it('summarizes trigger config without leaking objects', () => {
    expect(
      triggerSummary({
        type: 'schedule',
        key: 'weekly',
        config: { cron: '0 9 * * 1', timezone: 'Asia/Shanghai' },
        enabled: true,
      }),
    ).toBe('0 9 * * 1 · Asia/Shanghai');
    expect(
      triggerSummary({ type: 'channel', key: 'feishu', config: { ref: 'feishu:sales' }, enabled: true }),
    ).toBe('feishu:sales');
    expect(
      triggerSummary({ type: 'webhook', key: 'hook', config: { auth: 'hmac' }, enabled: true }),
    ).toBe('鉴权 hmac');
  });

  it('keeps rendered status distinguished from active', () => {
    expect(DEPLOYMENT_STATUS_LABELS.rendered).toBe('仅生成清单');
    expect(DEPLOYMENT_STATUS_LABELS.active).toBe('已生效');
  });
});
