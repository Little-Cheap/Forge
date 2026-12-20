import { useState } from 'react';
import { PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { App, Button, Card, Form, Input, Modal, Space, Table, Tag } from 'antd';
import type { TableColumnsType } from 'antd';
import { useNavigate } from 'react-router-dom';
import { useCreateWorkflow, useWorkflows } from '@/api/queries';
import type { WorkflowView } from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState, LoadingBlock } from '@/components/StateBlocks';
import { formatDateTime } from '@/lib/format';

interface CreateFormValues {
  key: string;
  name: string;
  description?: string;
  changelog?: string;
}

/** 新建流程使用合法的最小草稿（等待 1 秒占位），进入编排器后按需替换为工具/审批/分支步骤。 */
const STARTER_SPEC: Record<string, unknown> = {
  variables: {},
  triggers: [{ key: 'manual', type: 'manual' }],
  steps: [
    {
      id: 's1',
      name: '占位步骤',
      type: 'wait',
      seconds: 1,
      onError: 'fail',
    },
  ],
};

const TRIGGER_LABELS: Record<string, string> = {
  manual: '手动',
  webhook: 'Webhook',
  schedule: '定时',
  channel: '渠道事件',
};

export function WorkflowsPage() {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const workflowsQuery = useWorkflows();
  const createWorkflow = useCreateWorkflow();
  const [form] = Form.useForm<CreateFormValues>();
  const [open, setOpen] = useState(false);

  const submit = async (values: CreateFormValues) => {
    try {
      const detail = await createWorkflow.mutateAsync({
        key: values.key,
        name: values.name,
        description: values.description,
        changelog: values.changelog || '初始草稿',
        spec: STARTER_SPEC,
      });
      message.success('已创建流程草稿，请继续编排并发布');
      setOpen(false);
      form.resetFields();
      navigate(`/workflows/${detail.workflow.id}`);
    } catch (error) {
      message.error(error instanceof Error ? error.message : '创建流程失败');
    }
  };

  const columns: TableColumnsType<WorkflowView> = [
    {
      title: '流程',
      key: 'workflow',
      render: (_value, record) => (
        <Space direction="vertical" size={0}>
          <b>{record.name}</b>
          <span className="muted">{record.key}</span>
        </Space>
      ),
    },
    {
      title: '状态',
      dataIndex: 'status',
      width: 100,
      render: (value: string) => (
        <Tag color={value === 'active' ? 'green' : 'default'}>
          {value === 'active' ? '启用' : '已归档'}
        </Tag>
      ),
    },
    {
      title: '已发布版本',
      dataIndex: 'publishedVersion',
      width: 130,
      render: (value: number | null) =>
        value == null ? <Tag color="orange">未发布</Tag> : <Tag color="blue">v{value}</Tag>,
    },
    {
      title: '最新版本',
      key: 'latest',
      width: 140,
      render: (_value, record) =>
        record.latestVersion == null
          ? '—'
          : `v${record.latestVersion} · ${record.latestVersionStatus ?? '—'}`,
    },
    {
      title: '触发器',
      dataIndex: 'triggers',
      render: (value: WorkflowView['triggers']) =>
        value.length === 0 ? (
          <span className="muted">—</span>
        ) : (
          <Space wrap size={[4, 4]}>
            {value.map((trigger) => (
              <Tag key={trigger.key}>
                {TRIGGER_LABELS[trigger.type] ?? trigger.type}：{trigger.key}
              </Tag>
            ))}
          </Space>
        ),
    },
    {
      title: '更新时间',
      dataIndex: 'updatedAt',
      width: 170,
      render: (value: string | null) => formatDateTime(value),
    },
    {
      title: '操作',
      key: 'actions',
      width: 120,
      render: (_value, record) => (
        <Button
          size="small"
          type="link"
          onClick={(event) => {
            event.stopPropagation();
            navigate(`/workflows/${record.id}`);
          }}
        >
          打开编排器
        </Button>
      ),
    },
  ];

  return (
    <div>
      <PageHeader
        title="流程列表"
        description="版本化跨系统工作流：草稿可编辑、发布后不可变；步骤支持 MCP 工具、Agent/团队、人工审批、条件分支与等待。"
        actions={
          <Space>
            <Button icon={<ReloadOutlined />} onClick={() => void workflowsQuery.refetch()} />
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
              新建流程
            </Button>
          </Space>
        }
      />

      {workflowsQuery.isError ? (
        <ErrorState error={workflowsQuery.error} onRetry={() => void workflowsQuery.refetch()} />
      ) : null}

      <Card className="panel">
        {workflowsQuery.isLoading ? (
          <LoadingBlock rows={5} />
        ) : (
          <Table<WorkflowView>
            rowKey="id"
            columns={columns}
            dataSource={workflowsQuery.data ?? []}
            onRow={(record) => ({ onClick: () => navigate(`/workflows/${record.id}`) })}
            rowClassName={() => 'clickable-row'}
            pagination={false}
            locale={{
              emptyText: (
                <EmptyState
                  title="还没有流程"
                  description="创建第一个流程草稿，在表单式编排器中配置步骤并发布。"
                  endpoint="GET /api/v1/workflows"
                />
              ),
            }}
          />
        )}
      </Card>

      <Modal
        title="新建流程"
        open={open}
        width={560}
        onCancel={() => setOpen(false)}
        onOk={() => form.submit()}
        confirmLoading={createWorkflow.isPending}
        okText="创建草稿"
      >
        <Form<CreateFormValues>
          form={form}
          layout="vertical"
          onFinish={(values) => void submit(values)}
        >
          <Form.Item
            name="key"
            label="流程 Key"
            rules={[
              { required: true, message: '请输入流程 Key' },
              {
                pattern: /^[a-z][a-z0-9-]{1,47}$/,
                message: '以小写字母开头，仅含小写字母、数字与连字符，至少 2 位',
              },
            ]}
          >
            <Input placeholder="例如 ticket-triage" />
          </Form.Item>
          <Form.Item name="name" label="名称" rules={[{ required: true, message: '请输入名称' }]}>
            <Input placeholder="例如 工单智能分诊" maxLength={128} />
          </Form.Item>
          <Form.Item name="description" label="描述">
            <Input.TextArea rows={2} maxLength={500} placeholder="说明流程用途与边界" />
          </Form.Item>
          <Form.Item name="changelog" label="变更说明">
            <Input placeholder="初始草稿" maxLength={500} />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
