import { useState } from 'react';
import {
  ApiOutlined,
  DeleteOutlined,
  PlusOutlined,
  ReloadOutlined,
  SafetyCertificateOutlined,
  ThunderboltOutlined,
} from '@ant-design/icons';
import {
  App,
  Button,
  Card,
  Descriptions,
  Form,
  Input,
  Modal,
  Popconfirm,
  Select,
  Space,
  Table,
  Tag,
  Tooltip,
} from 'antd';
import type { TableColumnsType } from 'antd';
import {
  useCreateMcpServer,
  useDeleteToolPolicy,
  useMcpAction,
  useMcpServers,
  useMcpTools,
  useToolPolicies,
  useUpdateMcpServer,
  useUpdateMcpTool,
  useUpsertToolPolicy,
} from '@/api/queries';
import type {
  CreateMcpServerRequest,
  McpServerView,
  McpToolView,
  ToolPolicyView,
  UpsertToolPolicyRequest,
} from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState, LoadingBlock } from '@/components/StateBlocks';
import { formatDateTime } from '@/lib/format';

const STATUS_COLOR: Record<string, string> = {
  draft: 'default',
  published: 'green',
  disabled: 'red',
  deprecated: 'orange',
};

export function McpServersPage() {
  const { message } = App.useApp();
  const serversQuery = useMcpServers();
  const createServer = useCreateMcpServer();
  const updateServer = useUpdateMcpServer();
  const discover = useMcpAction('discover');
  const test = useMcpAction('test');
  const publish = useMcpAction('publish');
  const enable = useMcpAction('enable');
  const disable = useMcpAction('disable');
  const updateTool = useUpdateMcpTool();
  const policiesQuery = useToolPolicies();
  const upsertPolicy = useUpsertToolPolicy();
  const deletePolicy = useDeleteToolPolicy();
  const [form] = Form.useForm<CreateMcpServerRequest>();
  const [policyForm] = Form.useForm<UpsertToolPolicyRequest>();
  const [open, setOpen] = useState(false);
  const [editing, setEditing] = useState<McpServerView | null>(null);
  const [policyOpen, setPolicyOpen] = useState(false);
  const [selected, setSelected] = useState<McpServerView | null>(null);

  const servers = serversQuery.data ?? [];
  const toolsQuery = useMcpTools(selected?.id);
  const policies = policiesQuery.data ?? [];

  const openCreate = () => {
    setEditing(null);
    form.resetFields();
    form.setFieldsValue({
      transport: 'streamable_http',
      authType: 'bearer',
      riskLevel: 'medium',
      allowedHosts: [],
      limits: { timeoutSeconds: 30, maxResultBytes: 262144, maxRetries: 2 },
    });
    setOpen(true);
  };

  const openEdit = (record: McpServerView) => {
    setEditing(record);
    form.setFieldsValue({
      key: record.key,
      name: record.name,
      transport: record.transport,
      endpoint: record.endpoint,
      authType: record.authType,
      allowedHosts: record.allowedHosts,
    });
    setOpen(true);
  };

  const act = async (action: 'discover' | 'test' | 'publish' | 'enable' | 'disable', record: McpServerView) => {
    const runner = { discover, test, publish, enable, disable }[action];
    try {
      await runner.mutateAsync(record.id);
      message.success(`已执行 ${action}`);
    } catch (error) {
      message.error(error instanceof Error ? error.message : '操作失败');
    }
  };

  const submitServer = async (values: CreateMcpServerRequest) => {
    try {
      if (editing) {
        const updated = await updateServer.mutateAsync({
          serverId: editing.id,
          request: {
            name: values.name,
            transport: values.transport,
            endpoint: values.endpoint,
            authType: values.authType,
            secret: values.secret || undefined,
            allowedHosts: values.allowedHosts ?? [],
            riskLevel: values.riskLevel,
            limits: values.limits,
          },
        });
        message.success('MCP 服务已更新');
        setOpen(false);
        setEditing(null);
        form.resetFields();
        setSelected(updated);
        return;
      }
      const created = await createServer.mutateAsync({
        ...values,
        allowedHosts: values.allowedHosts ?? [],
      });
      message.success('MCP 服务已注册，请先发现工具并发布');
      setOpen(false);
      form.resetFields();
      setSelected(created);
    } catch (error) {
      message.error(error instanceof Error ? error.message : '保存失败');
    }
  };

  const submitPolicy = async (values: UpsertToolPolicyRequest) => {
    try {
      await upsertPolicy.mutateAsync(values);
      message.success('策略已保存');
      setPolicyOpen(false);
      policyForm.resetFields();
    } catch (error) {
      message.error(error instanceof Error ? error.message : '策略保存失败');
    }
  };

  const columns: TableColumnsType<McpServerView> = [
    {
      title: '服务',
      dataIndex: 'name',
      render: (_value, record) => (
        <Space direction="vertical" size={0}>
          <Button type="link" onClick={() => setSelected(record)}>{record.name}</Button>
          <span className="muted">{record.key} · {record.transport}</span>
        </Space>
      ),
    },
    {
      title: '状态',
      dataIndex: 'status',
      width: 110,
      render: (value: string) => <Tag color={STATUS_COLOR[value] ?? 'default'}>{value}</Tag>,
    },
    {
      title: '健康',
      dataIndex: 'health',
      width: 110,
      render: (value: Record<string, unknown>) => {
        const status = String(value?.status ?? 'unknown');
        return <Tag color={status === 'healthy' ? 'green' : status === 'unhealthy' ? 'red' : 'default'}>{status}</Tag>;
      },
    },
    {
      title: '凭据',
      dataIndex: 'secretMasked',
      width: 120,
      render: (value: string | null) => value ? <Tag>{value}</Tag> : <span className="muted">无</span>,
    },
    {
      title: '工具',
      dataIndex: 'toolCount',
      width: 80,
    },
    {
      title: '最近检查',
      dataIndex: 'lastTestedAt',
      width: 180,
      render: (value: string | null) => value ? formatDateTime(value) : '-',
    },
    {
      title: '操作',
      key: 'actions',
      width: 430,
      render: (_value, record) => (
        <Space size={4} wrap>
          <Tooltip title="拉取 tools/list 并缓存快照">
            <Button size="small" icon={<ReloadOutlined />} loading={discover.isPending}
              onClick={() => void act('discover', record)}>发现</Button>
          </Tooltip>
          <Button size="small" icon={<ThunderboltOutlined />} loading={test.isPending}
            onClick={() => void act('test', record)}>体检</Button>
          <Button size="small" icon={<ApiOutlined />} loading={publish.isPending}
            onClick={() => void act('publish', record)}>发布</Button>
          <Button size="small" loading={enable.isPending}
            onClick={() => void act('enable', record)}>启用</Button>
          <Button size="small" danger loading={disable.isPending}
            onClick={() => void act('disable', record)}>停用</Button>
          <Button size="small" onClick={() => openEdit(record)}>编辑</Button>
        </Space>
      ),
    },
  ];

  const toolColumns: TableColumnsType<McpToolView> = [
    {
      title: '工具',
      dataIndex: 'fullName',
      render: (_value, record) => (
        <Space direction="vertical" size={0}>
          <b>{record.fullName}</b>
          <span className="muted">{record.description}</span>
        </Space>
      ),
    },
    {
      title: '风险',
      dataIndex: 'riskLevel',
      width: 120,
      render: (value: string, record) => (
        <Select size="small" value={value} style={{ width: 96 }}
          options={['low', 'medium', 'high', 'critical'].map((item) => ({ value: item, label: item }))}
          onChange={(next) => {
            void updateTool.mutateAsync({ toolId: record.id, request: { riskLevel: next } })
              .then(() => message.success('风险等级已更新'))
              .catch((error: unknown) => message.error(error instanceof Error ? error.message : '更新失败'));
          }} />
      ),
    },
    {
      title: '默认策略',
      dataIndex: 'defaultPolicy',
      width: 130,
      render: (value: string, record) => (
        <Select size="small" value={value} style={{ width: 110 }}
          options={['allow', 'approval', 'deny'].map((item) => ({ value: item, label: item }))}
          onChange={(next) => {
            void updateTool.mutateAsync({ toolId: record.id, request: { defaultPolicy: next } })
              .then(() => message.success('默认策略已更新'))
              .catch((error: unknown) => message.error(error instanceof Error ? error.message : '更新失败'));
          }} />
      ),
    },
    {
      title: '启用',
      dataIndex: 'enabled',
      width: 80,
      render: (value: boolean, record) => (
        <Select size="small" value={value ? 'yes' : 'no'}
          options={[{ value: 'yes', label: '启用' }, { value: 'no', label: '停用' }]}
          onChange={(next) => {
            void updateTool.mutateAsync({ toolId: record.id, request: { enabled: next === 'yes' } })
              .then(() => message.success('工具状态已更新'))
              .catch((error: unknown) => message.error(error instanceof Error ? error.message : '更新失败'));
          }} />
      ),
    },
    {
      title: 'Schema 告警',
      dataIndex: 'schemaWarnings',
      render: (value: string[]) => value.length ? <Tag color="orange">{value.length} 条</Tag> : <Tag>无</Tag>,
    },
  ];

  const policyColumns: TableColumnsType<ToolPolicyView> = [
    { title: '主体', key: 'subject', render: (_v, r) => <Tag>{r.subjectType}{r.subjectId ? `:${r.subjectId}` : ''}</Tag> },
    { title: '工具', dataIndex: 'toolRef' },
    {
      title: '决策',
      dataIndex: 'decision',
      width: 110,
      render: (value: string) => <Tag color={value === 'allow' ? 'green' : value === 'deny' ? 'red' : 'orange'}>{value}</Tag>,
    },
    {
      title: '约束',
      dataIndex: 'constraints',
      render: (value: Record<string, unknown>) => <code>{JSON.stringify(value)}</code>,
    },
    {
      title: '',
      width: 60,
      render: (_v, record) => (
        <Popconfirm title="删除该策略？" onConfirm={() => void deletePolicy.mutateAsync(record.id)}>
          <Button size="small" danger type="text" icon={<DeleteOutlined />} />
        </Popconfirm>
      ),
    },
  ];

  return (
    <div className="page">
      <PageHeader
        title="MCP 服务与工具"
        description="租户级注册 HTTP/SSE MCP 服务；凭据加密托管、只展示掩码。工具目录、风险与默认策略在此维护。"
        actions={(
          <Space>
            <Button icon={<ReloadOutlined />} onClick={() => void serversQuery.refetch()}>刷新</Button>
            <Button type="primary" icon={<PlusOutlined />} onClick={openCreate}>注册服务</Button>
          </Space>
        )}
      />
      <Card>
        {serversQuery.isLoading ? <LoadingBlock /> : null}
        {serversQuery.isError ? <ErrorState error={serversQuery.error} onRetry={() => void serversQuery.refetch()} /> : null}
        {!serversQuery.isLoading && !serversQuery.isError && servers.length === 0 ? (
          <EmptyState title="还没有 MCP 服务" description="先注册一个 HTTP/SSE MCP 服务，再发现工具。" />
        ) : (
          <Table rowKey="id" dataSource={servers} columns={columns} pagination={{ pageSize: 10 }}
            onRow={(record) => ({ onClick: () => setSelected(record) })} />
        )}
      </Card>

      {selected ? (
        <>
          <Card
            title={`工具目录 · ${selected.name}`}
            extra={<Button size="small" onClick={() => setSelected(null)}>收起</Button>}
            className="mt-16"
          >
            <Descriptions size="small" column={4} className="mb-12">
              <Descriptions.Item label="Endpoint">{selected.endpoint}</Descriptions.Item>
              <Descriptions.Item label="鉴权">{selected.authType}</Descriptions.Item>
              <Descriptions.Item label="凭据">{selected.secretMasked ?? '无'}</Descriptions.Item>
              <Descriptions.Item label="白名单">{selected.allowedHosts.join(', ')}</Descriptions.Item>
            </Descriptions>
            {toolsQuery.isLoading ? <LoadingBlock /> : null}
            {toolsQuery.isError ? <ErrorState error={toolsQuery.error} onRetry={() => void toolsQuery.refetch()} /> : null}
            {toolsQuery.data?.length ? (
              <Table rowKey="id" size="small" dataSource={toolsQuery.data} columns={toolColumns}
                pagination={false} />
            ) : <EmptyState title="暂无工具快照" description="点击“发现”拉取 tools/list。" />}
          </Card>

          <Card
            title="调用策略"
            className="mt-16"
            extra={<Button size="small" type="primary" icon={<SafetyCertificateOutlined />}
              onClick={() => setPolicyOpen(true)}>新增策略</Button>}
          >
            {policiesQuery.isLoading ? <LoadingBlock /> : null}
            {policiesQuery.isError ? <ErrorState error={policiesQuery.error} onRetry={() => void policiesQuery.refetch()} /> : null}
            {policies.length ? <Table rowKey="id" size="small" dataSource={policies} columns={policyColumns}
              pagination={false} /> : <EmptyState title="暂无策略" description="未配置时按工具风险与默认策略执行。" />}
          </Card>
        </>
      ) : null}

      <Modal title={editing ? `编辑 MCP 服务 · ${editing.key}` : '注册 MCP 服务'} open={open}
        onCancel={() => { setOpen(false); setEditing(null); }}
        onOk={() => form.submit()} confirmLoading={createServer.isPending || updateServer.isPending} width={640}>
        <Form form={form} layout="vertical" onFinish={(values) => void submitServer(values)}>
          <Form.Item name="key" label="服务 Key" rules={[{ required: true }]}
            tooltip="小写字母开头，仅含小写字母、数字与短横线，2-32 位">
            <Input placeholder="crm-mcp" disabled={Boolean(editing)} />
          </Form.Item>
          <Form.Item name="name" label="名称" rules={[{ required: true }]}><Input /></Form.Item>
          <Form.Item name="transport" label="Transport" rules={[{ required: true }]}>
            <Select options={[
              { value: 'streamable_http', label: 'Streamable HTTP' },
              { value: 'sse', label: 'HTTP + SSE' },
            ]} />
          </Form.Item>
          <Form.Item name="endpoint" label="Endpoint" rules={[{ required: true }]}>
            <Input placeholder="https://mcp.example.com/mcp" />
          </Form.Item>
          <Form.Item name="authType" label="鉴权方式" rules={[{ required: true }]}>
            <Select options={[
              { value: 'bearer', label: 'Bearer Token' },
              { value: 'api_key', label: 'API Key' },
              { value: 'oauth2_client_credentials', label: 'OAuth2 Client Credentials' },
              { value: 'none', label: '无鉴权' },
            ]} />
          </Form.Item>
          <Form.Item noStyle shouldUpdate={(prev, next) => prev.authType !== next.authType}>
            {({ getFieldValue }) => getFieldValue('authType') !== 'none' ? (
              <Form.Item name="secret" label={editing ? 'Secret（留空表示不轮换）' : 'Secret'}
                rules={editing ? [] : [{ required: true }]}
                tooltip="加密落库，接口只返回掩码">
                <Input.Password autoComplete="new-password" placeholder={editing ? '留空则不修改' : ''} />
              </Form.Item>
            ) : null}
          </Form.Item>
          <Form.Item name="allowedHosts" label="出网白名单" tooltip="必须包含 endpoint 的 host">
            <Select mode="tags" tokenSeparators={[',']} placeholder="mcp.example.com" />
          </Form.Item>
        </Form>
      </Modal>

      <Modal title="新增工具策略" open={policyOpen} onCancel={() => setPolicyOpen(false)}
        onOk={() => policyForm.submit()} confirmLoading={upsertPolicy.isPending}>
        <Form form={policyForm} layout="vertical" onFinish={(values) => void submitPolicy(values)}
          initialValues={{ subjectType: 'tenant', decision: 'approval' }}>
          <Form.Item name="subjectType" label="主体类型" rules={[{ required: true }]}>
            <Select options={[
              { value: 'tenant', label: '租户' },
              { value: 'agent', label: 'Agent' },
              { value: 'team', label: '团队' },
              { value: 'role', label: '角色' },
            ]} />
          </Form.Item>
          <Form.Item noStyle shouldUpdate={(prev, next) => prev.subjectType !== next.subjectType}>
            {({ getFieldValue }) => getFieldValue('subjectType') !== 'tenant' ? (
              <Form.Item name="subjectId" label="主体 ID" rules={[{ required: true }]}>
                <Input placeholder="Agent/团队 UUID 或角色名" />
              </Form.Item>
            ) : null}
          </Form.Item>
          <Form.Item name="toolRef" label="工具引用" rules={[{ required: true }]}
            tooltip="支持 *、mcp.server.tool">
            <Input placeholder="mcp.crm.delete_customer" />
          </Form.Item>
          <Form.Item name="decision" label="决策" rules={[{ required: true }]}>
            <Select options={['allow', 'approval', 'deny'].map((value) => ({ value, label: value }))} />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
