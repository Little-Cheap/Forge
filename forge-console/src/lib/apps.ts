import type { AppSpecDocument, AppTriggerView } from '@/api/types';

export const VERSION_STATUS_LABELS: Record<string, string> = {
  draft: '草稿',
  published: '已发布',
  deprecated: '已废弃',
};

export const VERSION_STATUS_COLORS: Record<string, string> = {
  draft: 'gold',
  published: 'green',
  deprecated: 'default',
};

export const DEPLOYMENT_STATUS_LABELS: Record<string, string> = {
  pending: '待开始',
  deploying: '部署中',
  active: '已生效',
  rendered: '仅生成清单',
  failed: '失败',
  superseded: '已被替换',
  rolled_back: '已回滚',
};

export const DEPLOYMENT_STATUS_COLORS: Record<string, string> = {
  pending: 'default',
  deploying: 'processing',
  active: 'green',
  rendered: 'orange',
  failed: 'red',
  superseded: 'default',
  rolled_back: 'purple',
};

export const ENVIRONMENT_LABELS: Record<string, string> = {
  dev: '开发（本地驱动）',
  staging: '预发（本地驱动）',
  prod: '生产（K8s 清单）',
};

export const VISIBILITY_LABELS: Record<string, string> = {
  private: '仅负责人',
  roles: '指定角色',
  tenant: '同租户成员',
};

export function pageTypeLabel(type: string): string {
  if (type === 'chat') {
    return '问答';
  }
  if (type === 'form') {
    return '表单';
  }
  if (type === 'ticket') {
    return '工单入口';
  }
  return type;
}

export function triggerTypeLabel(type: string): string {
  if (type === 'webhook') {
    return 'Webhook';
  }
  if (type === 'schedule') {
    return '定时';
  }
  if (type === 'channel') {
    return '渠道';
  }
  if (type === 'event') {
    return '平台事件';
  }
  return type;
}

/** 触发器摘要：控制台表格与预览抽屉共用，避免两个页面各写一套格式。 */
export function triggerSummary(trigger: AppTriggerView): string {
  if (trigger.type === 'schedule') {
    const cron = String(trigger.config.cron ?? '');
    const timezone = String(trigger.config.timezone ?? '');
    return `${cron}${timezone ? ` · ${timezone}` : ''}`;
  }
  if (trigger.type === 'channel') {
    return String(trigger.config.ref ?? '未配置渠道');
  }
  if (trigger.type === 'webhook') {
    return `鉴权 ${String(trigger.config.auth ?? '未声明')}`;
  }
  return String(trigger.config.event ?? '');
}

export function specSummary(spec: AppSpecDocument | null | undefined): {
  pages: string;
  visibility: string;
  roles: string;
  environments: string;
} {
  if (!spec?.spec) {
    return { pages: '—', visibility: '—', roles: '—', environments: '—' };
  }
  const pages = (spec.spec.pages ?? [])
    .map((page) => `${page.title}(${pageTypeLabel(page.type)})`)
    .join('、');
  const permissions = spec.spec.permissions ?? {
    visibility: 'tenant',
    roles: [],
    allowAnonymous: false,
  };
  return {
    pages: pages || '—',
    visibility: VISIBILITY_LABELS[permissions.visibility] ?? permissions.visibility,
    roles: permissions.roles.length ? permissions.roles.join('、') : '—',
    environments: (spec.spec.environments ?? []).join('、') || '—',
  };
}
