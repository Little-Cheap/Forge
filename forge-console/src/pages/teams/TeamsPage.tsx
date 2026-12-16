import { useState } from 'react';
import { ApartmentOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import {
  App,
  Button,
  Card,
  Form,
  Input,
  InputNumber,
  Modal,
  Radio,
  Select,
  Space,
  Table,
  Tag,
} from 'antd';
import type { TableColumnsType } from 'antd';
import { useAgents, useCreateTeam, useTeams } from '@/api/queries';
import type { CreateTeamRequest, TeamView } from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState, LoadingBlock } from '@/components/StateBlocks';
import { formatDateTime } from '@/lib/format';

interface MemberFormValue {
  agentId: string;
  role: string;
  delegation: 'sync' | 'background';
  maxConcurrency: number;
}

interface TeamFormValues {
  key: string;
  name: string;
  description?: string;
  topology: 'supervisor' | 'pipeline';
  coordinatorAgentId?: string;
  members: MemberFormValue[];
  maxWallClockSeconds: number;
  maxTokensPerRun: number;
  synthesisStrategy: string;
}

const TOPOLOGY_LABELS: Record<string, string> = {
  supervisor: 'Supervisor 协调者',
  pipeline: 'Pipeline 流水线',
};

export function TeamsPage() {
  const { message } = App.useApp();
  const teamsQuery = useTeams();
  const agentsQuery = useAgents();
  const createTeam = useCreateTeam();
  const [form] = Form.useForm<TeamFormValues>();
  const [open, setOpen] = useState(false);
  const topology = Form.useWatch('topology', form) ?? 'supervisor';
  const agents = agentsQuery.data ?? [];
  const agentOptions = agents.map((agent) => ({
    value: agent.id,
    label: `${agent.name} · ${agent.key}`,
    disabled: agent.status !== 'active',
  }));

  const submit = async (values: TeamFormValues) => {
    const request: CreateTeamRequest = {
      key: values.key,
      name: values.name,
      description: values.description,
      topology: values.topology,
      coordinatorAgentId: values.topology === 'supervisor' ? values.coordinatorAgentId : undefined,
      members: values.members.map((member) => ({
        agentId: member.agentId,
        role: member.role,
        delegation: member.delegation,
        maxConcurrency: member.maxConcurrency,
      })),
      maxWallClockSeconds: values.maxWallClockSeconds,
      maxTokensPerRun: values.maxTokensPerRun,
      synthesisStrategy: values.synthesisStrategy,
    };
    try {
      await createTeam.mutateAsync(request);
      message.success('团队已创建');
      setOpen(false);
      form.resetFields();
    } catch (error) {
      message.error(error instanceof Error ? error.message : '创建失败');
    }
  };

  const columns: TableColumnsType<TeamView> = [
    {
      title: '团队',
      dataIndex: 'name',
      render: (value: string, record) => (
        <Space direction="vertical" size={0}>
          <b>{value}</b>
          <span className="muted">{record.key}</span>
        </Space>
      ),
    },
    {
      title: '拓扑',
      dataIndex: 'topology',
      width: 160,
      render: (value: string) => (
        <Tag color={value === 'supervisor' ? 'geekblue' : 'cyan'}>
          {TOPOLOGY_LABELS[value] ?? value}
        </Tag>
      ),
    },
    {
      title: '协调者',
      dataIndex: 'coordinatorAgentName',
      width: 150,
      render: (value: string | null) => value ?? '—',
    },
    {
      title: '成员',
      width: 260,
      render: (_value, record) => (
        <Space size={4} wrap>
          {record.members.map((member) => (
            <Tag key={member.agentId} color={member.publishedVersion ? 'blue' : 'red'}>
              {member.agentName} · {member.role}
            </Tag>
          ))}
        </Space>
      ),
    },
    {
      title: '限额',
      width: 180,
      render: (_value, record) => (
        <span className="muted">
          {record.maxWallClockSeconds ?? '—'}s / {record.maxTokensPerRun ?? '—'} tokens
        </span>
      ),
    },
    {
      title: '更新时间',
      dataIndex: 'updatedAt',
      width: 170,
      render: (value: string | null) => formatDateTime(value),
    },
  ];

  return (
    <div>
      <PageHeader
        title="团队编排"
        description="Supervisor 由协调者拆解任务并汇总成员结果；Pipeline 按成员顺序串行执行。成员必须引用已发布 Agent。"
        actions={
          <Space>
            <Button icon={<ReloadOutlined />} onClick={() => void teamsQuery.refetch()} />
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
              新建团队
            </Button>
          </Space>
        }
      />

      {teamsQuery.isError ? <ErrorState error={teamsQuery.error} onRetry={() => void teamsQuery.refetch()} /> : null}

      <Card className="panel">
        {teamsQuery.isLoading ? (
          <LoadingBlock rows={5} />
        ) : (
          <Table<TeamView>
            rowKey="id"
            columns={columns}
            dataSource={teamsQuery.data ?? []}
            pagination={{ pageSize: 10, hideOnSinglePage: true }}
            locale={{
              emptyText: (
                <EmptyState
                  title="还没有团队"
                  description="创建一个 Supervisor 团队：指定协调者和至少一个成员，然后到运行记录发起任务。"
                  endpoint="GET /api/v1/teams"
                  action={
                    <Button icon={<ApartmentOutlined />} onClick={() => setOpen(true)}>
                      新建团队
                    </Button>
                  }
                />
              ),
            }}
          />
        )}
      </Card>

      <Modal
        title="新建团队"
        open={open}
        width={760}
        onCancel={() => setOpen(false)}
        onOk={() => form.submit()}
        confirmLoading={createTeam.isPending}
        okText="创建团队"
      >
        <Form<TeamFormValues>
          form={form}
          layout="vertical"
          initialValues={{
            topology: 'supervisor',
            maxWallClockSeconds: 300,
            maxTokensPerRun: 60000,
            synthesisStrategy: 'coordinator-summary',
            members: [{ delegation: 'sync', maxConcurrency: 1 }],
          }}
          onFinish={(values) => void submit(values)}
        >
          <Space size={16} style={{ width: '100%' }} align="start">
            <Form.Item name="key" label="Key" rules={[{ required: true, message: '请输入 key' }]} style={{ flex: 1 }}>
              <Input placeholder="report-team" />
            </Form.Item>
            <Form.Item name="name" label="名称" rules={[{ required: true, message: '请输入名称' }]} style={{ flex: 1 }}>
              <Input placeholder="报表生成团队" />
            </Form.Item>
          </Space>
          <Form.Item name="description" label="描述">
            <Input placeholder="协调者拆解报表任务，成员分别检索与撰写" />
          </Form.Item>
          <Form.Item name="topology" label="协作拓扑">
            <Radio.Group>
              <Radio.Button value="supervisor">Supervisor</Radio.Button>
              <Radio.Button value="pipeline">Pipeline</Radio.Button>
            </Radio.Group>
          </Form.Item>
          {topology === 'supervisor' ? (
            <Form.Item
              name="coordinatorAgentId"
              label="协调者 Agent"
              rules={[{ required: true, message: 'Supervisor 必须指定协调者' }]}
            >
              <Select
                showSearch
                optionFilterProp="label"
                placeholder="选择负责拆解与汇总的 Agent"
                options={agentOptions}
              />
            </Form.Item>
          ) : null}
          <Space size={16} style={{ width: '100%' }} align="start">
            <Form.Item name="synthesisStrategy" label="汇总策略" style={{ width: 220 }}>
              <Select
                options={[
                  { value: 'coordinator-summary', label: '协调者汇总' },
                  { value: 'last-stage', label: '最后阶段输出' },
                  { value: 'concat', label: '按顺序拼接' },
                ]}
              />
            </Form.Item>
            <Form.Item name="maxWallClockSeconds" label="总超时（秒）" style={{ width: 150 }}>
              <InputNumber min={30} max={3600} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="maxTokensPerRun" label="Token 上限" style={{ width: 170 }}>
              <InputNumber min={1000} max={1000000} step={1000} style={{ width: '100%' }} />
            </Form.Item>
          </Space>

          <Form.List name="members">
            {(fields, { add, remove }) => (
              <Space direction="vertical" style={{ width: '100%' }}>
                {fields.map((field, index) => (
                  <Card key={field.key} size="small" title={`成员 ${index + 1}`} extra={
                    fields.length > 1 ? (
                      <Button size="small" danger onClick={() => remove(field.name)}>移除</Button>
                    ) : null
                  }>
                    <Space size={12} style={{ width: '100%' }} align="start" wrap>
                      <Form.Item
                        name={[field.name, 'agentId']}
                        label="Agent"
                        rules={[{ required: true, message: '请选择 Agent' }]}
                        style={{ width: 240 }}
                      >
                        <Select showSearch optionFilterProp="label" options={agentOptions} />
                      </Form.Item>
                      <Form.Item
                        name={[field.name, 'role']}
                        label="角色 / 子任务"
                        rules={[{ required: true, message: '请填写角色' }]}
                        style={{ width: 220 }}
                      >
                        <Input placeholder="资料检索与校验" />
                      </Form.Item>
                      <Form.Item name={[field.name, 'delegation']} label="委派" style={{ width: 120 }}>
                        <Select
                          options={[
                            { value: 'sync', label: '同步' },
                            { value: 'background', label: '后台' },
                          ]}
                        />
                      </Form.Item>
                      <Form.Item name={[field.name, 'maxConcurrency']} label="并发" style={{ width: 90 }}>
                        <InputNumber min={1} max={4} style={{ width: '100%' }} />
                      </Form.Item>
                    </Space>
                  </Card>
                ))}
                <Button type="dashed" block onClick={() => add({ delegation: 'sync', maxConcurrency: 1 })}>
                  添加成员（最多 6 个）
                </Button>
              </Space>
            )}
          </Form.List>
        </Form>
      </Modal>
    </div>
  );
}
