import { useState } from 'react';
import { PlusOutlined, ReloadOutlined, ThunderboltOutlined } from '@ant-design/icons';
import {
  App,
  Button,
  Card,
  Descriptions,
  Form,
  Input,
  InputNumber,
  Modal,
  Select,
  Space,
  Table,
  Tag,
  Tooltip,
} from 'antd';
import type { TableColumnsType } from 'antd';
import { useAgentTemplates, useAgents, useBatchCreateAgents, useCreateAgent } from '@/api/queries';
import type { AgentTemplateView, AgentView, CreateAgentRequest } from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState, LoadingBlock } from '@/components/StateBlocks';
import { formatDateTime } from '@/lib/format';
import { ROLE_LABELS } from '@/lib/labels';

const ROLE_OPTIONS = Object.entries(ROLE_LABELS).map(([value, label]) => ({ value, label }))
  .concat([
    { value: 'member', label: '普通成员' },
    { value: 'operator', label: '运营' },
  ]);

interface AgentFormValues {
  templateKey?: string;
  key: string;
  name: string;
  description?: string;
  modelAlias?: string;
  systemPrompt?: string;
  tools?: string[];
  kbRefs?: string[];
  visibility?: 'private' | 'team' | 'tenant';
  roles?: string[];
  maxTurns?: number;
}

interface BatchFormValues {
  templateKey: string;
  count: number;
  keyPrefix: string;
  namePrefix: string;
  description?: string;
  modelAlias?: string;
}

export function AgentsPage() {
  const { message } = App.useApp();
  const agentsQuery = useAgents();
  const templatesQuery = useAgentTemplates();
  const createAgent = useCreateAgent();
  const batchCreate = useBatchCreateAgents();
  const [form] = Form.useForm<AgentFormValues>();
  const [batchForm] = Form.useForm<BatchFormValues>();
  const [open, setOpen] = useState(false);
  const [batchOpen, setBatchOpen] = useState(false);
  const [detail, setDetail] = useState<AgentView | null>(null);

  const templates = templatesQuery.data ?? [];

  const applyTemplate = (templateKey: string) => {
    const template = templates.find((item) => item.key === templateKey);
    if (!template) {
      return;
    }
    form.setFieldsValue({
      modelAlias: template.modelAlias,
      systemPrompt: template.systemPrompt,
      tools: template.tools,
      kbRefs: template.kbRefs,
      name: template.name,
      description: template.description,
      key: form.getFieldValue('key') || template.defaultKeyPrefix,
    });
  };

  const submitAgent = async (values: AgentFormValues) => {
    const template = templates.find((item) => item.key === values.templateKey);
    const request: CreateAgentRequest = {
      ...values,
      tools: (values.tools ?? []).map((ref) => ({ ref, policy: 'allow' })),
      changelog: template ? `从模板 ${template.key} 创建` : '手工创建',
    };
    try {
      await createAgent.mutateAsync(request);
      message.success('Agent 已创建并发布 v1');
      setOpen(false);
      form.resetFields();
    } catch (error) {
      message.error(error instanceof Error ? error.message : '创建失败');
    }
  };

  const submitBatch = async (values: BatchFormValues) => {
    try {
      const created = await batchCreate.mutateAsync(values);
      message.success(`已按模板生成 ${created.length} 个 Agent`);
      setBatchOpen(false);
      batchForm.resetFields();
    } catch (error) {
      message.error(error instanceof Error ? error.message : '批量创建失败');
    }
  };

  const columns: TableColumnsType<AgentView> = [
    {
      title: 'Agent',
      dataIndex: 'name',
      render: (_value, record) => (
        <Space direction="vertical" size={0}>
          <Button type="link" onClick={() => setDetail(record)}>
            {record.name}
          </Button>
          <span className="muted">{record.key}</span>
        </Space>
      ),
    },
    {
      title: '状态',
      dataIndex: 'status',
      width: 100,
      render: (value: string) => (
        <Tag color={value === 'active' ? 'green' : 'default'}>{value === 'active' ? '启用' : '归档'}</Tag>
      ),
    },
    {
      title: '模型别名',
      dataIndex: 'modelAlias',
      width: 150,
      render: (value: string) => <Tag>{value}</Tag>,
    },
    {
      title: '版本',
      width: 90,
      render: (_value, record) => (record.currentVersion ? `v${record.currentVersion}` : '—'),
    },
    {
      title: '工具 / 知识库',
      width: 180,
      render: (_value, record) => (
        <Space size={4} wrap>
          <Tag color="blue">{record.tools.length} 个工具</Tag>
          <Tag color="purple">{record.knowledgeBases.length} 个知识库</Tag>
        </Space>
      ),
    },
    {
      title: '来源模板',
      dataIndex: 'templateKey',
      width: 150,
      render: (value: string | null) => (value ? <Tag>{value}</Tag> : '—'),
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
        title="Agent 工作室"
        description="手动或按模板创建 Agent，配置模型别名、工具、知识库与权限；创建即发布不可变 v1。"
        actions={
          <Space>
            <Tooltip title="刷新列表">
              <Button icon={<ReloadOutlined />} onClick={() => void agentsQuery.refetch()} />
            </Tooltip>
            <Button icon={<ThunderboltOutlined />} onClick={() => setBatchOpen(true)}>
              模板批量生成
            </Button>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
              新建 Agent
            </Button>
          </Space>
        }
      />

      {agentsQuery.isError ? <ErrorState error={agentsQuery.error} onRetry={() => void agentsQuery.refetch()} /> : null}

      <Card className="panel">
        {agentsQuery.isLoading ? (
          <LoadingBlock rows={5} />
        ) : (
          <Table<AgentView>
            rowKey="id"
            columns={columns}
            dataSource={agentsQuery.data ?? []}
            pagination={{ pageSize: 10, hideOnSinglePage: true }}
            locale={{
              emptyText: (
                <EmptyState
                  title="还没有 Agent"
                  description="先按模板创建一个，或在团队编排里直接选择内置模板生成的成员。"
                  endpoint="GET /api/v1/agents"
                />
              ),
            }}
          />
        )}
      </Card>

      <Modal
        title="新建 Agent"
        open={open}
        width={720}
        onCancel={() => setOpen(false)}
        onOk={() => form.submit()}
        confirmLoading={createAgent.isPending}
        okText="创建并发布"
      >
        <Form<AgentFormValues>
          form={form}
          layout="vertical"
          initialValues={{ visibility: 'tenant', roles: ['agent_developer'], maxTurns: 4 }}
          onFinish={(values) => void submitAgent(values)}
        >
          <Form.Item name="templateKey" label="创建模板（可选）">
            <Select
              allowClear
              placeholder="选择后用模板默认提示词，仍可覆盖以下字段"
              options={templates.map((template: AgentTemplateView) => ({
                value: template.key,
                label: `${template.name} · ${template.key}`,
              }))}
              onChange={(value) => value && applyTemplate(value)}
            />
          </Form.Item>
          <Space size={16} style={{ width: '100%' }} align="start">
            <Form.Item name="key" label="Key" rules={[{ required: true, message: '请输入 key' }]} style={{ flex: 1 }}>
              <Input placeholder="cs-assistant" />
            </Form.Item>
            <Form.Item name="name" label="名称" rules={[{ required: true, message: '请输入名称' }]} style={{ flex: 1 }}>
              <Input placeholder="客服助手" />
            </Form.Item>
          </Space>
          <Form.Item name="description" label="描述">
            <Input placeholder="处理售前咨询与工单创建" />
          </Form.Item>
          <Space size={16} style={{ width: '100%' }} align="start">
            <Form.Item name="modelAlias" label="模型别名" style={{ width: 220 }}>
              <Input placeholder="forge-standard" />
            </Form.Item>
            <Form.Item name="visibility" label="可见范围" style={{ width: 160 }}>
              <Select
                options={[
                  { value: 'private', label: '私有' },
                  { value: 'team', label: '团队' },
                  { value: 'tenant', label: '租户' },
                ]}
              />
            </Form.Item>
            <Form.Item name="maxTurns" label="最大轮次" style={{ width: 140 }}>
              <InputNumber min={1} max={20} style={{ width: '100%' }} />
            </Form.Item>
          </Space>
          <Form.Item name="systemPrompt" label="系统提示" rules={[{ required: true, message: '请输入系统提示' }]}>
            <Input.TextArea rows={4} placeholder="你是企业知识助手……" />
          </Form.Item>
          <Form.Item name="tools" label="工具引用" extra="格式 builtin:knowledge_search 或 mcp:server.tool">
            <Select mode="tags" placeholder="输入工具引用后回车" />
          </Form.Item>
          <Form.Item name="kbRefs" label="知识库 key">
            <Select mode="tags" placeholder="输入知识库 key 后回车" />
          </Form.Item>
          <Form.Item name="roles" label="可管理角色">
            <Select mode="multiple" options={ROLE_OPTIONS} />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        title="模板驱动的批量生成"
        open={batchOpen}
        width={560}
        onCancel={() => setBatchOpen(false)}
        onOk={() => batchForm.submit()}
        confirmLoading={batchCreate.isPending}
        okText="生成"
      >
        <Form<BatchFormValues>
          form={batchForm}
          layout="vertical"
          initialValues={{ count: 3, keyPrefix: 'analyst', namePrefix: '分析员' }}
          onFinish={(values) => void submitBatch(values)}
        >
          <Form.Item name="templateKey" label="模板" rules={[{ required: true, message: '请选择模板' }]}>
            <Select
              options={templates.map((template) => ({
                value: template.key,
                label: `${template.name} · ${template.key}`,
              }))}
            />
          </Form.Item>
          <Space size={16} style={{ width: '100%' }} align="start">
            <Form.Item name="count" label="数量" rules={[{ required: true }]} style={{ width: 120 }}>
              <InputNumber min={1} max={10} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="keyPrefix" label="Key 前缀" rules={[{ required: true }]} style={{ flex: 1 }}>
              <Input placeholder="analyst" />
            </Form.Item>
            <Form.Item name="namePrefix" label="名称前缀" rules={[{ required: true }]} style={{ flex: 1 }}>
              <Input placeholder="分析员" />
            </Form.Item>
          </Space>
          <Form.Item name="modelAlias" label="模型别名（覆盖模板）">
            <Input placeholder="forge-standard" />
          </Form.Item>
          <Form.Item name="description" label="描述">
            <Input placeholder="批量生成说明" />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        title={detail?.name}
        open={Boolean(detail)}
        footer={null}
        onCancel={() => setDetail(null)}
        width={640}
      >
        {detail ? (
          <Descriptions column={2} size="small" bordered>
            <Descriptions.Item label="Key" span={2}>{detail.key}</Descriptions.Item>
            <Descriptions.Item label="模型别名">{detail.modelAlias}</Descriptions.Item>
            <Descriptions.Item label="版本">v{detail.currentVersion ?? '—'}</Descriptions.Item>
            <Descriptions.Item label="工具" span={2}>{detail.tools.join('、') || '—'}</Descriptions.Item>
            <Descriptions.Item label="知识库" span={2}>{detail.knowledgeBases.join('、') || '—'}</Descriptions.Item>
            <Descriptions.Item label="最大轮次">{detail.maxTurns ?? '—'}</Descriptions.Item>
            <Descriptions.Item label="超时（秒）">{detail.timeoutSeconds ?? '—'}</Descriptions.Item>
            <Descriptions.Item label="创建时间" span={2}>{formatDateTime(detail.createdAt)}</Descriptions.Item>
          </Descriptions>
        ) : null}
      </Modal>
    </div>
  );
}
