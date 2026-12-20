import { useState } from 'react';
import { CheckOutlined, CloseOutlined, ReloadOutlined } from '@ant-design/icons';
import { App, Button, Card, Input, Modal, Segmented, Space, Table, Tag, Typography } from 'antd';
import type { TableColumnsType } from 'antd';
import { useNavigate } from 'react-router-dom';
import { useApprovalDecision, useApprovals } from '@/api/queries';
import type { ApprovalView } from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState, LoadingBlock } from '@/components/StateBlocks';
import { formatDateTime } from '@/lib/format';

const STATUS_COLOR: Record<string, string> = {
  pending: 'orange',
  approved: 'green',
  rejected: 'red',
  expired: 'default',
};

export function ApprovalsPage() {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const [status, setStatus] = useState('pending');
  const approvalsQuery = useApprovals(status);
  const decision = useApprovalDecision();
  const [active, setActive] = useState<ApprovalView | null>(null);
  const [action, setAction] = useState<'APPROVE' | 'REJECT'>('APPROVE');
  const [comment, setComment] = useState('');

  const rows = approvalsQuery.data?.items ?? [];

  const submit = async () => {
    if (!active) {
      return;
    }
    try {
      await decision.mutateAsync({ approvalId: active.id, decision: action, comment });
      message.success(action === 'APPROVE' ? '已通过（高风险需第二位审批人）' : '已拒绝');
      setActive(null);
      setComment('');
    } catch (error) {
      message.error(error instanceof Error ? error.message : '审批失败');
    }
  };

  const columns: TableColumnsType<ApprovalView> = [
    {
      title: '工具',
      dataIndex: 'toolRef',
      render: (_value, record) => {
        const isWorkflow = record.targetType === 'workflow'
          || record.toolRef.startsWith('workflow.');
        return (
          <Space direction="vertical" size={0}>
            <Space size={6}>
              <b>{record.toolRef}</b>
              <Tag color={isWorkflow ? 'purple' : 'blue'}>
                {isWorkflow ? '工作流审批' : '工具调用'}
              </Tag>
            </Space>
            {isWorkflow ? (
              <Button
                size="small"
                type="link"
                style={{ padding: 0, height: 'auto' }}
                onClick={() => navigate(`/workflows/runs/${record.runId}`)}
              >
                查看流程运行 {record.runId}
              </Button>
            ) : (
              <Typography.Text type="secondary">Run {record.runId}</Typography.Text>
            )}
          </Space>
        );
      },
    },
    {
      title: '风险',
      dataIndex: 'riskLevel',
      width: 90,
      render: (value: string) => <Tag color={value === 'high' ? 'red' : 'orange'}>{value}</Tag>,
    },
    {
      title: '状态',
      dataIndex: 'status',
      width: 100,
      render: (value: string) => <Tag color={STATUS_COLOR[value] ?? 'default'}>{value}</Tag>,
    },
    {
      title: '四眼进度',
      key: 'progress',
      width: 110,
      render: (_value, record) => `${record.approvedCount} / ${record.requiredApprovals}`,
    },
    {
      title: '参数摘要',
      dataIndex: 'argsPreview',
      render: (value: Record<string, unknown>) => (
        <code className="maskable">{JSON.stringify(value)}</code>
      ),
    },
    {
      title: '过期时间',
      dataIndex: 'expiresAt',
      width: 180,
      render: (value: string) => formatDateTime(value),
    },
    {
      title: '操作',
      key: 'actions',
      width: 180,
      render: (_value, record) => record.status !== 'pending' ? (
        <Typography.Text type="secondary">{record.comment ?? record.decidedBy ?? '-'}</Typography.Text>
      ) : (
        <Space>
          <Button size="small" type="primary" icon={<CheckOutlined />} disabled={!record.canApprove}
            onClick={() => { setActive(record); setAction('APPROVE'); }}>通过</Button>
          <Button size="small" danger icon={<CloseOutlined />} disabled={!record.canApprove}
            onClick={() => { setActive(record); setAction('REJECT'); }}>拒绝</Button>
        </Space>
      ),
    },
  ];

  return (
    <div className="page">
      <PageHeader
        title="审批队列"
        description="approval 策略触发的工具调用与流程人工审批节点都会暂停运行并出现在这里；高风险默认要求两名不同审批人，发起人不能自批。"
        actions={(
          <Space>
            <Segmented value={status} onChange={(value) => setStatus(String(value))}
              options={[
                { value: 'pending', label: '待审批' },
                { value: 'approved', label: '已通过' },
                { value: 'rejected', label: '已拒绝' },
                { value: 'expired', label: '已过期' },
              ]} />
            <Button icon={<ReloadOutlined />} onClick={() => void approvalsQuery.refetch()}>刷新</Button>
          </Space>
        )}
      />
      <Card>
        {approvalsQuery.isLoading ? <LoadingBlock /> : null}
        {approvalsQuery.isError ? <ErrorState error={approvalsQuery.error} onRetry={() => void approvalsQuery.refetch()} /> : null}
        {!approvalsQuery.isLoading && !approvalsQuery.isError && rows.length === 0 ? (
          <EmptyState title="没有待审批记录" description="高风险或 approval 策略工具调用会出现在这里。" />
        ) : (
          <Table rowKey="id" dataSource={rows} columns={columns} pagination={{ pageSize: 20 }}
            expandable={{
              expandedRowRender: (record) => (
                <Space direction="vertical" size={4}>
                  <div>发起人：{record.requestedBy}</div>
                  <div>审批人范围：{record.approverRoles.length ? record.approverRoles.join(', ') : '任意审批角色'}</div>
                  {record.decisions.map((item) => (
                    <div key={item.id}>{item.approverId} · {item.decision} · {item.comment ?? ''}</div>
                  ))}
                </Space>
              ),
            }} />
        )}
      </Card>

      <Modal title={action === 'APPROVE' ? '通过审批' : '拒绝审批'}
        open={Boolean(active)} onCancel={() => setActive(null)}
        onOk={() => void submit()} confirmLoading={decision.isPending} okText="提交决策">
        <Input.TextArea rows={3} value={comment} onChange={(event) => setComment(event.target.value)}
          placeholder="审批意见（可选，500 字以内）" maxLength={500} showCount />
      </Modal>
    </div>
  );
}
