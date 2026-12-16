import { useState } from 'react';
import { PlayCircleOutlined, ReloadOutlined } from '@ant-design/icons';
import {
  App,
  Button,
  Card,
  Form,
  Input,
  Modal,
  Radio,
  Select,
  Space,
  Table,
  Tag,
} from 'antd';
import type { TableColumnsType } from 'antd';
import { useNavigate } from 'react-router-dom';
import { useAgents, useCreateRun, useRuns, useTeams } from '@/api/queries';
import type { RunQuery } from '@/api/queries';
import type { RunView } from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState, LoadingBlock } from '@/components/StateBlocks';
import { formatDateTime } from '@/lib/format';
import { runStatusColor, runStatusLabel } from '@/lib/runs';

interface RunFormValues {
  targetType: 'team' | 'agent';
  targetId: string;
  goal: string;
}

export function RunsPage() {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const [query, setQuery] = useState<RunQuery>({ page: 1, pageSize: 20 });
  const runsQuery = useRuns(query);
  const teamsQuery = useTeams();
  const agentsQuery = useAgents();
  const createRun = useCreateRun();
  const [form] = Form.useForm<RunFormValues>();
  const [open, setOpen] = useState(false);
  const targetType = Form.useWatch('targetType', form) ?? 'team';

  const submit = async (values: RunFormValues) => {
    try {
      const run = await createRun.mutateAsync({
        teamId: values.targetType === 'team' ? values.targetId : undefined,
        agentId: values.targetType === 'agent' ? values.targetId : undefined,
        goal: values.goal,
      });
      message.success('已入队，正在执行');
      setOpen(false);
      form.resetFields();
      navigate(`/runs/${run.id}`);
    } catch (error) {
      message.error(error instanceof Error ? error.message : '创建运行失败');
    }
  };

  const columns: TableColumnsType<RunView> = [
    {
      title: '状态',
      dataIndex: 'status',
      width: 110,
      render: (value: string) => <Tag color={runStatusColor(value)}>{runStatusLabel(value)}</Tag>,
    },
    {
      title: '执行目标',
      width: 230,
      render: (_value, record) => (
        <Space direction="vertical" size={0}>
          <b>{record.teamName ?? record.agentName ?? '—'}</b>
          <span className="muted">
            {record.topology} · {record.teamId ? '团队' : '单 Agent'}
          </span>
        </Space>
      ),
    },
    {
      title: '目标',
      dataIndex: 'goal',
      ellipsis: true,
      render: (value: string) => <span title={value}>{value}</span>,
    },
    {
      title: '模型',
      dataIndex: 'mock',
      width: 120,
      render: (value: boolean) => (
        <Tag color={value ? 'orange' : 'green'}>{value ? 'Mock' : '真实'}</Tag>
      ),
    },
    {
      title: 'Turn / Step',
      width: 120,
      render: (_value, record) => `${record.turnCount} / ${record.stepCount}`,
    },
    {
      title: 'Tokens',
      dataIndex: 'totalTokens',
      width: 110,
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
        title="运行记录"
        description="查看 Run / Turn / Step 追踪；Mock 模型会显式标注。失败或取消的运行可从最近检查点续跑。"
        actions={
          <Space>
            <Select
              allowClear
              placeholder="全部状态"
              style={{ width: 140 }}
              value={query.status}
              onChange={(value) => setQuery((prev) => ({ ...prev, status: value, page: 1 }))}
              options={[
                'queued',
                'running',
                'succeeded',
                'failed',
                'canceled',
                'expired',
              ].map((status) => ({ value: status, label: runStatusLabel(status) }))}
            />
            <Select
              allowClear
              placeholder="全部团队"
              style={{ width: 180 }}
              value={query.teamId}
              onChange={(value) => setQuery((prev) => ({ ...prev, teamId: value, page: 1 }))}
              options={(teamsQuery.data ?? []).map((team) => ({ value: team.id, label: team.name }))}
            />
            <Button icon={<ReloadOutlined />} onClick={() => void runsQuery.refetch()} />
            <Button type="primary" icon={<PlayCircleOutlined />} onClick={() => setOpen(true)}>
              发起运行
            </Button>
          </Space>
        }
      />

      {runsQuery.isError ? <ErrorState error={runsQuery.error} onRetry={() => void runsQuery.refetch()} /> : null}

      <Card className="panel">
        {runsQuery.isLoading ? (
          <LoadingBlock rows={5} />
        ) : (
          <Table<RunView>
            rowKey="id"
            columns={columns}
            dataSource={runsQuery.data?.items ?? []}
            onRow={(record) => ({ onClick: () => navigate(`/runs/${record.id}`) })}
            rowClassName={() => 'clickable-row'}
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
                  title="还没有运行记录"
                  description="选择一个团队或 Agent，输入目标后发起运行。"
                  endpoint="GET /api/v1/runs"
                />
              ),
            }}
          />
        )}
      </Card>

      <Modal
        title="发起运行"
        open={open}
        width={600}
        onCancel={() => setOpen(false)}
        onOk={() => form.submit()}
        confirmLoading={createRun.isPending}
        okText="入队执行"
      >
        <Form<RunFormValues>
          form={form}
          layout="vertical"
          initialValues={{ targetType: 'team' }}
          onFinish={(values) => void submit(values)}
        >
          <Form.Item name="targetType" label="执行目标">
            <Radio.Group>
              <Radio.Button value="team">团队</Radio.Button>
              <Radio.Button value="agent">单 Agent</Radio.Button>
            </Radio.Group>
          </Form.Item>
          <Form.Item
            name="targetId"
            label={targetType === 'team' ? '团队' : 'Agent'}
            rules={[{ required: true, message: '请选择执行目标' }]}
          >
            <Select
              showSearch
              optionFilterProp="label"
              placeholder={targetType === 'team' ? '选择团队' : '选择 Agent'}
              options={
                targetType === 'team'
                  ? (teamsQuery.data ?? []).map((team) => ({
                      value: team.id,
                      label: `${team.name} · ${team.topology}`,
                    }))
                  : (agentsQuery.data ?? [])
                      .filter((agent) => agent.status === 'active')
                      .map((agent) => ({ value: agent.id, label: `${agent.name} · ${agent.key}` }))
              }
            />
          </Form.Item>
          <Form.Item
            name="goal"
            label="运行目标"
            rules={[{ required: true, message: '请输入运行目标' }]}
          >
            <Input.TextArea
              rows={4}
              placeholder="例如：整理 Q4 各区域销售额并输出一页摘要，标注数据来源。"
            />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
