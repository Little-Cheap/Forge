import { useState } from 'react';
import {
  ArrowLeftOutlined,
  PauseCircleOutlined,
  ReloadOutlined,
  RollbackOutlined,
  SafetyCertificateOutlined,
} from '@ant-design/icons';
import {
  Alert,
  App,
  Button,
  Card,
  Descriptions,
  Empty,
  Space,
  Table,
  Tabs,
  Tag,
  Timeline,
} from 'antd';
import type { TableColumnsType } from 'antd';
import { useNavigate, useParams } from 'react-router-dom';
import {
  useCancelWorkflowRun,
  useResumeWorkflowRun,
  useWorkflowRun,
} from '@/api/queries';
import type { WorkflowEventView, WorkflowStepView, WorkflowTurnView } from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { ErrorState, LoadingBlock } from '@/components/StateBlocks';
import { formatDateTime } from '@/lib/format';
import { isRunActive, isRunTerminal, runStatusColor, runStatusLabel } from '@/lib/runs';

const STEP_TYPE_LABELS: Record<string, string> = {
  mcp_tool: 'MCP 工具',
  agent: 'Agent 运行',
  team: '团队运行',
  approval: '人工审批',
  condition: '条件分支',
  wait: '等待',
  compensation: '失败补偿',
};

const TRIGGER_LABELS: Record<string, string> = {
  manual: '手动',
  webhook: 'Webhook',
  schedule: '定时',
  channel: '渠道事件',
};

function StepTable({ steps }: { steps: WorkflowStepView[] }) {
  const columns: TableColumnsType<WorkflowStepView> = [
    {
      title: '类型',
      dataIndex: 'type',
      width: 120,
      render: (value: string) => STEP_TYPE_LABELS[value] ?? value,
    },
    { title: '节点', dataIndex: 'nodeId', width: 150 },
    {
      title: '状态',
      dataIndex: 'status',
      width: 110,
      render: (value: string) => <Tag color={runStatusColor(value)}>{runStatusLabel(value)}</Tag>,
    },
    { title: '尝试', dataIndex: 'attempt', width: 70 },
    {
      title: '耗时',
      dataIndex: 'latencyMs',
      width: 90,
      render: (value: number | null) => (value == null ? '—' : `${value} ms`),
    },
    {
      title: '输入 / 输出',
      render: (_value, record) => (
        <details>
          <summary>
            {record.error
              ? `失败：${record.error}`
              : record.type === 'compensation'
                ? `补偿 ${String(record.input.compensates ?? '')} · ${String(record.input.toolRef ?? '')}`
                : record.type === 'mcp_tool'
                  ? `${String(record.input.toolRef ?? '')} · ${JSON.stringify(record.output).slice(0, 120)}`
                  : record.type === 'condition'
                    ? `${String(record.output.branch ?? '')} → ${String(record.output.next ?? '结束')}`
                    : record.type === 'approval'
                      ? `${String(record.output.decision ?? record.status)} · ${String(record.output.approvalId ?? '')}`
                      : `查看 JSON`}
          </summary>
          <div className="muted" style={{ margin: '6px 0' }}>
            stepKey：{record.stepKey}
          </div>
          <pre className="trace-pre">{JSON.stringify(record.input, null, 2)}</pre>
          <pre className="trace-pre">{JSON.stringify(record.output, null, 2)}</pre>
        </details>
      ),
    },
  ];
  return (
    <Table<WorkflowStepView>
      rowKey="id"
      size="small"
      columns={columns}
      dataSource={steps}
      pagination={false}
    />
  );
}

function TracePanel({ turns, steps }: { turns: WorkflowTurnView[]; steps: WorkflowStepView[] }) {
  if (turns.length === 0) {
    return <Empty description="还没有 Turn 记录，流程可能仍在排队" />;
  }
  return (
    <Timeline
      items={turns.map((turn) => ({
        color:
          turn.status === 'failed'
            ? 'red'
            : turn.status === 'succeeded'
              ? 'green'
              : turn.status === 'waiting_approval'
                ? 'orange'
                : 'blue',
        children: (
          <div>
            <Space wrap>
              <b>Turn {turn.seq}</b>
              <Tag>{STEP_TYPE_LABELS[turn.nodeType] ?? turn.nodeType}</Tag>
              <b>{turn.nodeId}</b>
              <Tag color={runStatusColor(turn.status)}>{runStatusLabel(turn.status)}</Tag>
              <span className="muted">{formatDateTime(turn.startedAt)}</span>
            </Space>
            {turn.error ? (
              <Alert type="error" showIcon message={turn.error} style={{ marginTop: 8 }} />
            ) : null}
            <pre className="trace-pre">{JSON.stringify(turn.output, null, 2)}</pre>
            <StepTable steps={steps.filter((step) => step.turnSeq === turn.seq)} />
          </div>
        ),
      }))}
    />
  );
}

function EventPanel({ events }: { events: WorkflowEventView[] }) {
  if (events.length === 0) {
    return <Empty description="还没有事件" />;
  }
  return (
    <Timeline
      items={events.map((event) => ({
        color: event.type.includes('failed')
          ? 'red'
          : event.type.includes('succeeded')
            ? 'green'
            : event.type.includes('waiting') || event.type.includes('approval')
              ? 'orange'
              : 'blue',
        children: (
          <div>
            <Space wrap>
              <b>{event.seq}</b>
              <Tag>{event.type}</Tag>
              <span className="muted">{formatDateTime(event.createdAt)}</span>
            </Space>
            <pre className="trace-pre">{JSON.stringify(event.payload, null, 2)}</pre>
          </div>
        ),
      }))}
    />
  );
}

export function WorkflowRunDetailPage() {
  const { id } = useParams<{ id: string }>();
  return <WorkflowRunDetailContent key={id} runId={id} />;
}

function WorkflowRunDetailContent({ runId }: { runId: string | undefined }) {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const runQuery = useWorkflowRun(runId);
  const cancelRun = useCancelWorkflowRun();
  const resumeRun = useResumeWorkflowRun();
  const [actionError, setActionError] = useState<string | null>(null);

  if (runQuery.isError) {
    return (
      <div>
        <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/workflows/runs')}>
          返回
        </Button>
        <ErrorState error={runQuery.error} onRetry={() => void runQuery.refetch()} />
      </div>
    );
  }
  if (runQuery.isLoading || !runQuery.data) {
    return <LoadingBlock rows={8} />;
  }

  const { run, turns, steps, events, checkpoints } = runQuery.data;

  const cancel = async () => {
    setActionError(null);
    try {
      await cancelRun.mutateAsync(run.id);
      message.success('已请求取消');
    } catch (error) {
      setActionError(error instanceof Error ? error.message : '取消失败');
    }
  };

  const resume = async () => {
    setActionError(null);
    try {
      await resumeRun.mutateAsync(run.id);
      message.success('已从检查点重新入队');
    } catch (error) {
      setActionError(error instanceof Error ? error.message : '续跑失败');
    }
  };

  return (
    <div>
      <PageHeader
        title="工作流运行追踪"
        description={
          <Space wrap>
            <Tag color={runStatusColor(run.status)}>{runStatusLabel(run.status)}</Tag>
            <span>
              {run.workflowName ?? run.workflowKey} · v{run.workflowVersion}
            </span>
            <span className="muted">Run {run.id}</span>
          </Space>
        }
        actions={
          <Space wrap>
            <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/workflows/runs')}>
              返回
            </Button>
            <Button icon={<ReloadOutlined />} onClick={() => void runQuery.refetch()} />
            {run.status === 'waiting_approval' ? (
              <Button
                type="primary"
                icon={<SafetyCertificateOutlined />}
                onClick={() => navigate('/mcp/approvals')}
              >
                前往审批队列
              </Button>
            ) : null}
            {isRunActive(run.status) ? (
              <Button
                danger
                icon={<PauseCircleOutlined />}
                loading={cancelRun.isPending}
                onClick={() => void cancel()}
              >
                取消运行
              </Button>
            ) : null}
            {isRunTerminal(run.status) && run.status !== 'succeeded' ? (
              <Button
                icon={<RollbackOutlined />}
                loading={resumeRun.isPending}
                onClick={() => void resume()}
              >
                从检查点续跑
              </Button>
            ) : null}
          </Space>
        }
      />

      {actionError ? (
        <Alert type="error" showIcon message={actionError} style={{ marginBottom: 16 }} />
      ) : null}
      {run.errorMessage ? (
        <Alert
          type="error"
          showIcon
          style={{ marginBottom: 16 }}
          message={`${run.errorCode ?? '流程运行失败'}：${run.errorMessage}`}
        />
      ) : null}
      {run.cancelRequested && isRunActive(run.status) ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          message="已请求取消，将在当前步骤结束或等待点退出"
        />
      ) : null}
      {run.status === 'waiting_approval' ? (
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 16 }}
          message="流程正在等待人工审批"
          description="审批通过或拒绝后流程会自动恢复执行；也可在审批队列中处理。"
        />
      ) : null}

      <Card className="panel" style={{ marginBottom: 16 }}>
        <Descriptions column={3} size="small">
          <Descriptions.Item label="流程">
            {run.workflowName ?? run.workflowKey}（{run.workflowKey}）
          </Descriptions.Item>
          <Descriptions.Item label="版本">v{run.workflowVersion}</Descriptions.Item>
          <Descriptions.Item label="触发方式">
            <Tag>{TRIGGER_LABELS[run.triggerType] ?? run.triggerType}</Tag>
            {run.triggerKey || '—'}
          </Descriptions.Item>
          <Descriptions.Item label="当前步骤">{run.currentStepId ?? '—'}</Descriptions.Item>
          <Descriptions.Item label="尝试次数">
            {run.attempt} / {run.maxAttempts}
          </Descriptions.Item>
          <Descriptions.Item label="幂等键">{run.idempotencyKey ?? '—'}</Descriptions.Item>
          <Descriptions.Item label="开始">{formatDateTime(run.startedAt)}</Descriptions.Item>
          <Descriptions.Item label="结束">{formatDateTime(run.endedAt)}</Descriptions.Item>
          <Descriptions.Item label="发起人">{run.requestedBy ?? '—'}</Descriptions.Item>
        </Descriptions>
        <div style={{ marginTop: 12 }}>
          <b>触发输入</b>
          <pre className="trace-pre">{JSON.stringify(run.input, null, 2)}</pre>
        </div>
        <div style={{ marginTop: 12 }}>
          <b>输出</b>
          {Object.keys(run.output ?? {}).length > 0 ? (
            <pre className="trace-pre">{JSON.stringify(run.output, null, 2)}</pre>
          ) : (
            <div className="muted">尚未产出</div>
          )}
        </div>
      </Card>

      <Card className="panel">
        <Tabs
          items={[
            {
              key: 'trace',
              label: `执行轨迹（${turns.length} Turn / ${steps.length} Step）`,
              children: <TracePanel turns={turns} steps={steps} />,
            },
            {
              key: 'events',
              label: `事件（${events.length}）`,
              children: <EventPanel events={events} />,
            },
            {
              key: 'checkpoints',
              label: `检查点（${checkpoints.length}）`,
              children: (
                <Table
                  rowKey="seq"
                  size="small"
                  pagination={false}
                  dataSource={checkpoints}
                  columns={[
                    { title: 'Seq', dataIndex: 'seq', width: 90 },
                    { title: 'State Version', dataIndex: 'stateVersion', width: 140 },
                    {
                      title: '创建时间',
                      dataIndex: 'createdAt',
                      render: (value: string | null) => formatDateTime(value),
                    },
                  ]}
                />
              ),
            },
          ]}
        />
      </Card>
    </div>
  );
}
