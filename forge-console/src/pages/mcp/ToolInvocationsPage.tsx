import { useState } from 'react';
import { ReloadOutlined } from '@ant-design/icons';
import { App, Button, Card, Input, Select, Space, Table, Tag, Typography } from 'antd';
import type { TableColumnsType } from 'antd';
import { useToolInvocations } from '@/api/queries';
import type { ToolInvocationView } from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState, LoadingBlock } from '@/components/StateBlocks';
import { formatDateTime } from '@/lib/format';

const STATUS_COLOR: Record<string, string> = {
  succeeded: 'green',
  failed: 'red',
  denied: 'orange',
  running: 'blue',
};

export function ToolInvocationsPage() {
  const { message } = App.useApp();
  const [status, setStatus] = useState<string | undefined>();
  const [toolRef, setToolRef] = useState('');
  const query = useToolInvocations({ status, toolRef: toolRef || undefined, pageSize: 50 });
  const rows = query.data?.items ?? [];

  const columns: TableColumnsType<ToolInvocationView> = [
    {
      title: '工具',
      dataIndex: 'toolRef',
      render: (_value, record) => (
        <Space direction="vertical" size={0}>
          <b>{record.toolRef}</b>
          <Typography.Text type="secondary">Run {record.runId}</Typography.Text>
        </Space>
      ),
    },
    {
      title: '状态',
      dataIndex: 'status',
      width: 100,
      render: (value: string) => <Tag color={STATUS_COLOR[value] ?? 'default'}>{value}</Tag>,
    },
    {
      title: '决策',
      dataIndex: 'decision',
      width: 100,
      render: (value: string) => <Tag>{value}</Tag>,
    },
    {
      title: '重试',
      dataIndex: 'retryCount',
      width: 70,
    },
    {
      title: '耗时',
      dataIndex: 'latencyMs',
      width: 90,
      render: (value: number | null) => value == null ? '-' : `${value} ms`,
    },
    {
      title: '错误',
      dataIndex: 'errorCode',
      width: 180,
      render: (value: string | null, record) => value ? (
        <Space direction="vertical" size={0}>
          <Tag color="red">{value}</Tag>
          <Typography.Text type="secondary">{record.errorMessage}</Typography.Text>
        </Space>
      ) : '-',
    },
    {
      title: '时间',
      dataIndex: 'createdAt',
      width: 180,
      render: (value: string | null) => value ? formatDateTime(value) : '-',
    },
  ];

  return (
    <div className="page">
      <PageHeader
        title="MCP 调用日志"
        description="每次工具调用都有审计记录；参数与结果在展示前脱敏。deny 不会请求上游，approval 会记录审批号。"
        actions={(
          <Space>
            <Input.Search placeholder="按 toolRef 过滤" allowClear style={{ width: 260 }}
              onSearch={(value) => setToolRef(value.trim())} />
            <Select allowClear placeholder="状态" style={{ width: 130 }} value={status}
              onChange={(value) => setStatus(value)}
              options={['succeeded', 'failed', 'denied', 'running'].map((value) => ({ value, label: value }))} />
            <Button icon={<ReloadOutlined />} onClick={() => {
              void query.refetch();
              message.success('已刷新');
            }}>刷新</Button>
          </Space>
        )}
      />
      <Card>
        {query.isLoading ? <LoadingBlock /> : null}
        {query.isError ? <ErrorState error={query.error} onRetry={() => void query.refetch()} /> : null}
        {!query.isLoading && !query.isError && rows.length === 0 ? (
          <EmptyState title="暂无调用记录" description="带 toolCalls 的 Agent Run 执行后会写入这里。" />
        ) : (
          <Table rowKey="id" dataSource={rows} columns={columns} pagination={{ pageSize: 20 }}
            expandable={{
              expandedRowRender: (record) => (
                <Space direction="vertical" size={6} style={{ maxWidth: '100%' }}>
                  <div><b>步骤：</b>{record.stepKey} · <b>审批：</b>{record.approvalId ?? '-'}</div>
                  <div><b>参数摘要：</b><code className="maskable">{JSON.stringify(record.argsPreview)}</code></div>
                  <div><b>结果预览：</b><pre className="maskable">{record.resultPreview ?? '-'}</pre></div>
                  <div><b>参数摘要 Hash：</b><code>{record.argsDigest}</code></div>
                </Space>
              ),
            }} />
        )}
      </Card>
    </div>
  );
}
