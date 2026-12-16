import { useState } from 'react';
import {
  ArrowLeftOutlined,
  PauseCircleOutlined,
  ReloadOutlined,
  RollbackOutlined,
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
import { useCancelRun, useResumeRun, useRun } from '@/api/queries';
import type { RunEventView, RunStepView, RunTurnView } from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { ErrorState, LoadingBlock } from '@/components/StateBlocks';
import { formatDateTime } from '@/lib/format';
import {
  isRunActive,
  isRunTerminal,
  parseJsonObject,
  runMockLabel,
  runStatusColor,
  runStatusLabel,
  runStepTypeLabel,
  stepResultSummary,
  stepToolArgumentSummary,
  stepToolCalls,
  summarizeValue,
} from '@/lib/runs';

const STEP_STATUS_COLORS: Record<string, string> = {
  succeeded: 'green',
  running: 'blue',
  failed: 'red',
  skipped: 'default',
  canceled: 'default',
};

function StepTable({ steps }: { steps: RunStepView[] }) {
  const columns: TableColumnsType<RunStepView> = [
    { title: '类型', dataIndex: 'type', width: 110, render: (value: string) => runStepTypeLabel(value) },
    { title: 'Agent', dataIndex: 'agentName', width: 130, render: (value: string | null) => value ?? '—' },
    {
      title: '状态',
      dataIndex: 'status',
      width: 100,
      render: (value: string) => <Tag color={STEP_STATUS_COLORS[value] ?? 'default'}>{runStatusLabel(value)}</Tag>,
    },
    { title: '尝试', dataIndex: 'attempt', width: 70 },
    { title: '耗时', dataIndex: 'latencyMs', width: 90, render: (value: number | null) => (value == null ? '—' : `${value} ms`) },
    {
      title: 'Tokens',
      width: 110,
      render: (_value, record) => `${record.tokenIn}/${record.tokenOut}`,
    },
    {
      title: '输入 / 输出',
      render: (_value, record) => {
        const calls = stepToolCalls(record);
        return (
          <details>
            <summary>
              {record.error
                ? `失败：${record.error}`
                : calls.length > 0
                  ? `模型请求工具：${calls.map((call) => call.name).join('、')}`
                  : record.type === 'tool'
                    ? `${record.stepKey}｜${stepResultSummary(record)}`
                    : '查看 JSON'}
            </summary>
            {record.type === 'tool' ? (
              <div className="muted" style={{ margin: '6px 0' }}>
                参数摘要：{stepToolArgumentSummary(record)}
              </div>
            ) : null}
            <pre className="trace-pre">{record.input}</pre>
            <pre className="trace-pre">{record.output}</pre>
          </details>
        );
      },
    },
  ];
  return (
    <Table<RunStepView>
      rowKey="id"
      size="small"
      columns={columns}
      dataSource={steps}
      pagination={false}
    />
  );
}

/** 工具调用明细：模型请求的工具、参数摘要、结果摘要与审批号。 */
function ToolCallPanel({ steps }: { steps: RunStepView[] }) {
  const toolSteps = steps.filter((step) => step.type === 'tool');
  if (toolSteps.length === 0) {
    return <Empty description="本次运行没有工具调用（或未配置工具循环）" />;
  }
  const columns: TableColumnsType<RunStepView> = [
    {
      title: '工具',
      width: 220,
      render: (_value, record) => {
        const input = parseJsonObject(record.input);
        return <span>{String(input?.toolRef ?? record.stepKey)}</span>;
      },
    },
    {
      title: '状态',
      dataIndex: 'status',
      width: 100,
      render: (value: string) => <Tag color={STEP_STATUS_COLORS[value] ?? 'default'}>{runStatusLabel(value)}</Tag>,
    },
    {
      title: '参数摘要',
      width: 280,
      render: (_value, record) => <span className="muted">{stepToolArgumentSummary(record)}</span>,
    },
    {
      title: '结果摘要',
      render: (_value, record) => <span className="muted">{stepResultSummary(record)}</span>,
    },
    {
      title: '审批号',
      width: 150,
      render: (_value, record) => {
        const output = parseJsonObject(record.output);
        return output?.approvalId ? <Tag color="orange">{summarizeValue(output.approvalId, 36)}</Tag> : '—';
      },
    },
    {
      title: '耗时',
      dataIndex: 'latencyMs',
      width: 90,
      render: (value: number | null) => (value == null ? '—' : `${value} ms`),
    },
  ];
  return (
    <Table<RunStepView>
      rowKey="id"
      size="small"
      columns={columns}
      dataSource={toolSteps}
      pagination={false}
    />
  );
}

function TracePanel({ turns, steps }: { turns: RunTurnView[]; steps: RunStepView[] }) {
  if (turns.length === 0) {
    return <Empty description="还没有 Turn 记录，运行可能仍在排队" />;
  }
  return (
    <Timeline
      items={turns.map((turn) => ({
        color: turn.status === 'failed' ? 'red' : turn.status === 'succeeded' ? 'green' : 'blue',
        children: (
          <div>
            <Space wrap>
              <b>Turn {turn.seq}</b>
              <Tag color={STEP_STATUS_COLORS[turn.status] ?? 'default'}>{runStatusLabel(turn.status)}</Tag>
              <span className="muted">{turn.agentName ?? '—'}</span>
            </Space>
            {turn.error ? <Alert type="error" showIcon message={turn.error} style={{ marginTop: 8 }} /> : null}
            <div className="muted" style={{ margin: '6px 0' }}>{turn.input}</div>
            {turn.output ? <pre className="trace-pre">{turn.output}</pre> : null}
            <StepTable steps={steps.filter((step) => step.turnSeq === turn.seq)} />
          </div>
        ),
      }))}
    />
  );
}

function EventPanel({ events }: { events: RunEventView[] }) {
  if (events.length === 0) {
    return <Empty description="还没有事件" />;
  }
  return (
    <Timeline
      items={events.map((event) => ({
        color: event.type.includes('failed') ? 'red' : event.type.includes('completed') ? 'green' : 'blue',
        children: (
          <div>
            <Space>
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

export function RunDetailPage() {
  const { id } = useParams<{ id: string }>();
  return <RunDetailContent key={id} runId={id} />;
}

function RunDetailContent({ runId }: { runId: string | undefined }) {
  const { message: messageApi } = App.useApp();
  const navigate = useNavigate();
  const runQuery = useRun(runId);
  const cancelRun = useCancelRun();
  const resumeRun = useResumeRun();
  const [actionError, setActionError] = useState<string | null>(null);

  if (runQuery.isError) {
    return (
      <div>
        <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/runs')}>返回</Button>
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
      messageApi.success('已请求取消');
    } catch (error) {
      setActionError(error instanceof Error ? error.message : '取消失败');
    }
  };

  const resume = async () => {
    setActionError(null);
    try {
      await resumeRun.mutateAsync(run.id);
      messageApi.success('已从检查点重新入队');
    } catch (error) {
      setActionError(error instanceof Error ? error.message : '续跑失败');
    }
  };

  return (
    <div>
      <PageHeader
        title="运行追踪"
        description={
          <Space wrap>
            <Tag color={runStatusColor(run.status)}>{runStatusLabel(run.status)}</Tag>
            <span>{run.teamName ?? run.agentName ?? '—'}</span>
            <span className="muted">Run {run.id}</span>
          </Space>
        }
        actions={
          <Space>
            <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/runs')}>返回</Button>
            <Button icon={<ReloadOutlined />} onClick={() => void runQuery.refetch()} />
            {isRunActive(run.status) ? (
              <Button danger icon={<PauseCircleOutlined />} loading={cancelRun.isPending} onClick={() => void cancel()}>
                取消运行
              </Button>
            ) : null}
            {isRunTerminal(run.status) && run.status !== 'succeeded' ? (
              <Button icon={<RollbackOutlined />} loading={resumeRun.isPending} onClick={() => void resume()}>
                从检查点续跑
              </Button>
            ) : null}
          </Space>
        }
      />

      {run.mock ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          message={runMockLabel(true)}
          description="本次运行调用了模型网关的 Mock Provider，结果仅用于流程验证，不代表真实模型质量。"
        />
      ) : null}
      {actionError ? <Alert type="error" showIcon message={actionError} style={{ marginBottom: 16 }} /> : null}
      {run.errorMessage ? (
        <Alert
          type="error"
          showIcon
          style={{ marginBottom: 16 }}
          message={`${run.errorCode ?? '运行失败'}：${run.errorMessage}`}
        />
      ) : null}

      <Card className="panel" style={{ marginBottom: 16 }}>
        <Descriptions column={3} size="small">
          <Descriptions.Item label="拓扑">
            <Tag>{run.topology}</Tag>
          </Descriptions.Item>
          <Descriptions.Item label="轮次 / 步骤">{`${run.turnCount} / ${run.stepCount}`}</Descriptions.Item>
          <Descriptions.Item label="尝试次数">{run.attempt}</Descriptions.Item>
          <Descriptions.Item label="Tokens">{`${run.tokenIn} 入 / ${run.tokenOut} 出`}</Descriptions.Item>
          <Descriptions.Item label="开始">{formatDateTime(run.startedAt)}</Descriptions.Item>
          <Descriptions.Item label="结束">{formatDateTime(run.endedAt)}</Descriptions.Item>
          <Descriptions.Item label="目标" span={3}>{run.goal}</Descriptions.Item>
        </Descriptions>
        <div style={{ marginTop: 12 }}>
          <b>最终输出</b>
          {run.output ? <pre className="trace-pre">{run.output}</pre> : <div className="muted">尚未产出</div>}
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
              key: 'tools',
              label: `工具调用（${steps.filter((step) => step.type === 'tool').length}）`,
              children: <ToolCallPanel steps={steps} />,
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
