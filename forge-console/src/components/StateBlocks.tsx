import type { ReactNode } from 'react';
import { Alert, Button, Empty, Skeleton, Space, Typography } from 'antd';
import { describeApiError } from '@/api/client';

interface EmptyStateProps {
  title: string;
  description?: ReactNode;
  endpoint?: string;
  action?: ReactNode;
}

export function EmptyState({ title, description, endpoint, action }: EmptyStateProps) {
  return (
    <Empty
      image={Empty.PRESENTED_IMAGE_SIMPLE}
      description={
        <div className="empty-copy">
          <div className="empty-title">{title}</div>
          {description ? <div className="empty-desc">{description}</div> : null}
          {endpoint ? <code className="endpoint">{endpoint}</code> : null}
        </div>
      }
    >
      {action}
    </Empty>
  );
}

interface ErrorStateProps {
  error: unknown;
  onRetry?: () => void;
  compact?: boolean;
}

export function ErrorState({ error, onRetry, compact }: ErrorStateProps) {
  const detail = describeApiError(error);
  return (
    <Alert
      type="error"
      showIcon
      className={compact ? 'state-alert compact' : 'state-alert'}
      message={`${detail.title}${detail.status ? `（HTTP ${detail.status}）` : ''}`}
      description={
        <div className="error-detail">
          <div>{detail.detail}</div>
          <Space size={12} wrap className="error-meta">
            {detail.code ? <Typography.Text code>{detail.code}</Typography.Text> : null}
            {detail.traceId ? (
              <Typography.Text type="secondary">traceId: {detail.traceId}</Typography.Text>
            ) : null}
          </Space>
          {onRetry ? (
            <Button size="small" onClick={onRetry}>
              重试
            </Button>
          ) : null}
        </div>
      }
    />
  );
}

interface NotImplementedNoticeProps {
  feature: string;
  endpoint: string;
  milestone?: string;
  extra?: ReactNode;
}

export function NotImplementedNotice({ feature, endpoint, milestone, extra }: NotImplementedNoticeProps) {
  return (
    <Alert
      type="info"
      showIcon
      className="state-alert"
      message={`${feature}接口尚未实现`}
      description={
        <div className="notice-detail">
          <div>
            本页按原型保留信息结构与空状态，不会生成或展示模拟数据。
            {milestone ? ` 预计在 ${milestone} 提供。` : ''}
          </div>
          <code className="endpoint">{endpoint}</code>
          {extra}
        </div>
      }
    />
  );
}

export function LoadingBlock({ rows = 4 }: { rows?: number }) {
  return <Skeleton active paragraph={{ rows }} />;
}
