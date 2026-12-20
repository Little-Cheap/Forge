import { useState } from 'react';
import { PlayCircleOutlined, ReloadOutlined } from '@ant-design/icons';
import { App, Button, Card, Input, Modal, Select, Space, Table, Tag } from 'antd';
import type { TableColumnsType } from 'antd';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { useTriggerWorkflow, useWorkflows, useWorkflowRuns } from '@/api/queries';
import type { WorkflowRunQuery } from '@/api/queries';
import type { WorkflowRunView } from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState, LoadingBlock } from '@/components/StateBlocks';
import { formatDateTime } from '@/lib/format';
import { isRunActive, runStatusColor, runStatusLabel } from '@/lib/runs';

const TRIGGER_LABELS: Record<string, string> = {
  manual: '手动',
  webhook: 'Webhook',
  schedule: '定时',
  channel: '渠道事件',
};

export function WorkflowRunsPage() {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const initialWorkflowId = searchParams.get('workflowId') ?? undefined;
  const [query, setQuery] = useState<WorkflowRunQuery>({
    workflowId: initialWorkflowId,
    page: 1,
    pageSize: 20,
  });
  const runsQuery = useWorkflowRuns(query);
  const workflowsQuery = useWorkflows();
  const triggerWorkflow = useTriggerWorkflow();
  const [open, setOpen] = useState(false);
  const [workflowId, setWorkflowId] = useState<string | undefined>(initialWorkflowId);
  const [inputText, setInputText] = useState('{\n  "message": "hello"\n}');
  const [idempotencyKey, setIdempotencyKey] = useState('');

  const publishedWorkflows = (workflowsQuery.data ?? []).filter(
    (workflow) => workflow.publishedVersion != null,
  );

  const submit = async () => {
    if (!workflowId) {
      message.error('请选择要触发的流程');
      return;
    }
    let input: Record<string, unknown>;
    try {
      const parsed = inputText.trim() ? JSON.parse(inputText) : {};
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
        throw new Error('触发输入必须是 JSON 对象');
      }
      input = parsed as Record<string, unknown>;
    } catch (error) {
      message.error(error instanceof Error ? error.message : '触发输入不是合法 JSON');
      return;
    }
    try {
      const result = await triggerWorkflow.mutateAsync({
        workflowId,
        input,
        idempotencyKey: idempotencyKey.trim() || undefined,
      });
      message.success(result.created ? '已入队执行' : '幂等键命中，返回已有运行');
      setOpen(false);
      navigate(`/workflows/runs/${result.run.id}`);
    } catch (error) {
      message.error(error instanceof Error ? error.message : '触发失败');
    }
  };

  const columns: TableColumnsType<WorkflowRunView> = [
    {
      title: '状态',
      dataIndex: 'status',
      width: 110,
      render: (value: string) => <Tag color={runStatusColor(value)}>{runStatusLabel(value)}</Tag>,
    },
    {
      title: '流程',
      key: 'workflow',
      render: (_value, record) => (
        <Space direction="vertical" size={0}>
          <b>{record.workflowName ?? record.workflowKey}</b>
          <span className="muted">
            {record.workflowKey} · v{record.workflowVersion}
          </span>
        </Space>
      ),
    },
    {
      title: '触发',
      key: 'trigger',
      width: 170,
      render: (_value, record) => (
        <Space direction="vertical" size={0}>
          <Tag>{TRIGGER_LABELS[record.triggerType] ?? record.triggerType}</Tag>
          <span className="muted">{record.triggerKey || '—'}</span>
        </Space>
      ),
    },
    {
      title: '当前步骤',
      dataIndex: 'currentStepId',
      width: 120,
      render: (value: string | null) => value ?? '—',
    },
    {
      title: 'Turn / Step',
      width: 110,
      render: (_value, record) => `${record.turnCount} / ${record.stepCount}`,
    },
    {
      title: '尝试',
      width: 80,
      render: (_value, record) => `${record.attempt} / ${record.maxAttempts}`,
    },
    {
      title: '错误',
      key: 'error',
      ellipsis: true,
      render: (_value, record) =>
        record.errorMessage ? (
          <span title={record.errorMessage}>
            {record.errorCode ? `${record.errorCode}：` : ''}
            {record.errorMessage}
          </span>
        ) : (
          <span className="muted">—</span>
        ),
    },
    {
      title: '创建时间',
      dataIndex: 'createdAt',
      width: 170,
      render: (value: string | null) => formatDateTime(value),
    },
  ];

  return (
    <div>
      <PageHeader
        title="流程运行与轨迹"
        description="查看工作流 Run / Turn / Step 状态、审批暂停、重试、补偿与检查点续跑；所有运行均真实执行，不伪造成功。"
        actions={
          <Space wrap>
            <Select
              allowClear
              placeholder="全部状态"
              style={{ width: 150 }}
              value={query.status}
              onChange={(value) => setQuery((prev) => ({ ...prev, status: value, page: 1 }))}
              options={[
                'queued',
                'running',
                'waiting_approval',
                'succeeded',
                'failed',
                'canceled',
                'expired',
              ].map((status) => ({ value: status, label: runStatusLabel(status) }))}
            />
            <Select
              allowClear
              placeholder="全部流程"
              style={{ width: 200 }}
              value={query.workflowId}
              onChange={(value) => setQuery((prev) => ({ ...prev, workflowId: value, page: 1 }))}
              options={(workflowsQuery.data ?? []).map((workflow) => ({
                value: workflow.id,
                label: `${workflow.name} · ${workflow.key}`,
              }))}
            />
            <Button icon={<ReloadOutlined />} onClick={() => void runsQuery.refetch()} />
            <Button type="primary" icon={<PlayCircleOutlined />} onClick={() => setOpen(true)}>
              手动触发
            </Button>
          </Space>
        }
      />

      {runsQuery.isError ? (
        <ErrorState error={runsQuery.error} onRetry={() => void runsQuery.refetch()} />
      ) : null}

      <Card className="panel">
        {runsQuery.isLoading ? (
          <LoadingBlock rows={5} />
        ) : (
          <Table<WorkflowRunView>
            rowKey="id"
            columns={columns}
            dataSource={runsQuery.data?.items ?? []}
            onRow={(record) => ({ onClick: () => navigate(`/workflows/runs/${record.id}`) })}
            rowClassName={(record) => (isRunActive(record.status) ? 'clickable-row' : 'clickable-row')}
            pagination={{
              current: query.page,
              pageSize: query.pageSize,
              total: runsQuery.data?.total ?? 0,
              showSizeChanger: false,
              onChange: (page) => setQuery((prev) => ({ ...prev, page })),
            }}
            locale={{
              emptyText: (
                <EmptyState
                  title="还没有流程运行"
                  description="发布流程后，通过手动、Webhook、定时或渠道事件触发。"
                  endpoint="GET /api/v1/workflow-runs"
                />
              ),
            }}
          />
        )}
      </Card>

      <Modal
        title="手动触发流程"
        open={open}
        width={620}
        onCancel={() => setOpen(false)}
        onOk={() => void submit()}
        confirmLoading={triggerWorkflow.isPending}
        okText="入队执行"
      >
        <div className="muted" style={{ marginBottom: 4 }}>
          选择已发布流程
        </div>
        <Select
          style={{ width: '100%', marginBottom: 12 }}
          value={workflowId}
          onChange={setWorkflowId}
          placeholder="选择已发布流程"
          options={publishedWorkflows.map((workflow) => ({
            value: workflow.id,
            label: `${workflow.name} · ${workflow.key} · v${workflow.publishedVersion}`,
          }))}
        />
        <div className="muted" style={{ marginBottom: 4 }}>
          触发输入 input（JSON）
        </div>
        <Input.TextArea rows={6} value={inputText} onChange={(event) => setInputText(event.target.value)} />
        <div className="muted" style={{ margin: '12px 0 4px' }}>
          幂等键（可选）
        </div>
        <Input
          value={idempotencyKey}
          onChange={(event) => setIdempotencyKey(event.target.value)}
          placeholder="相同幂等键重复触发返回同一次运行"
          maxLength={200}
        />
      </Modal>
    </div>
  );
}
