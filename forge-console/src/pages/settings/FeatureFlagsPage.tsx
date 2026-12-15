import { useEffect, useState } from 'react';
import { PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import {
  Alert,
  App,
  Button,
  Card,
  Form,
  Input,
  Modal,
  Popconfirm,
  Space,
  Switch,
  Table,
  Tag,
  Tooltip,
} from 'antd';
import type { TableColumnsType } from 'antd';
import { Link } from 'react-router-dom';
import { describeApiError } from '@/api/client';
import { useDeleteFeatureFlag, useFeatureFlags, useUpsertFeatureFlag } from '@/api/queries';
import type { FeatureFlagView } from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState } from '@/components/StateBlocks';
import { formatDateTime, prettyJson } from '@/lib/format';

interface FlagFormValues {
  key: string;
  enabled: boolean;
  config: string;
}

const FLAG_HINTS: Record<string, string> = {
  'app.platform.enabled': '应用平台扩展位开关；启动开关仍由环境变量控制',
  'agent.debug.enabled': 'Agent 调试入口',
};

function configObject(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : {};
}

export function FeatureFlagsPage() {
  const { message } = App.useApp();
  const flagsQuery = useFeatureFlags();
  const upsert = useUpsertFeatureFlag();
  const remove = useDeleteFeatureFlag();
  const [form] = Form.useForm<FlagFormValues>();
  const [modalOpen, setModalOpen] = useState(false);
  const [editing, setEditing] = useState<FeatureFlagView | null>(null);
  const [togglingKey, setTogglingKey] = useState<string | null>(null);

  useEffect(() => {
    if (!modalOpen) {
      return;
    }
    if (editing) {
      form.setFieldsValue({
        key: editing.key,
        enabled: editing.enabled,
        config: prettyJson(editing.config),
      });
    } else {
      form.setFieldsValue({ key: '', enabled: false, config: '{}' });
    }
  }, [editing, form, modalOpen]);

  const openCreate = () => {
    setEditing(null);
    setModalOpen(true);
  };

  const openEdit = (record: FeatureFlagView) => {
    setEditing(record);
    setModalOpen(true);
  };

  const submit = async (values: FlagFormValues) => {
    let config: Record<string, unknown>;
    try {
      const parsed: unknown = values.config.trim() ? JSON.parse(values.config) : {};
      if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
        throw new Error('config 必须是 JSON 对象');
      }
      config = parsed as Record<string, unknown>;
    } catch (error) {
      message.error(
        error instanceof Error ? `config 不是合法 JSON 对象：${error.message}` : 'config 不是合法 JSON',
      );
      return;
    }

    try {
      await upsert.mutateAsync({ key: values.key.trim(), enabled: values.enabled, config });
      message.success(editing ? '功能开关已更新，变更已写入审计' : '功能开关已创建，变更已写入审计');
      setModalOpen(false);
    } catch (error) {
      const detail = describeApiError(error);
      message.error(`${detail.title}：${detail.detail}`);
    }
  };

  const toggle = async (record: FeatureFlagView, enabled: boolean) => {
    setTogglingKey(record.key);
    try {
      await upsert.mutateAsync({ key: record.key, enabled, config: configObject(record.config) });
      message.success(`已${enabled ? '开启' : '关闭'} ${record.key}，变更已写入审计`);
    } catch (error) {
      const detail = describeApiError(error);
      message.error(`${detail.title}：${detail.detail}`);
    } finally {
      setTogglingKey(null);
    }
  };

  const columns: TableColumnsType<FeatureFlagView> = [
    {
      title: '开关',
      dataIndex: 'key',
      key: 'key',
      width: 320,
      render: (value: string) => (
        <div>
          <div className="mono flag-key">{value}</div>
          <div className="muted">{FLAG_HINTS[value] ?? '租户级功能开关'}</div>
        </div>
      ),
    },
    {
      title: '状态',
      dataIndex: 'enabled',
      key: 'enabled',
      width: 110,
      render: (value: boolean, record) => (
        <Switch
          checked={value}
          loading={togglingKey === record.key}
          disabled={togglingKey !== null && togglingKey !== record.key}
          onChange={(checked) => void toggle(record, checked)}
          checkedChildren="开"
          unCheckedChildren="关"
        />
      ),
    },
    {
      title: '配置',
      dataIndex: 'config',
      key: 'config',
      render: (value: unknown) => <code className="config-preview">{JSON.stringify(value ?? {})}</code>,
    },
    {
      title: '更新时间',
      dataIndex: 'updatedAt',
      key: 'updatedAt',
      width: 180,
      render: (value: string | null) => <span className="mono-cell">{formatDateTime(value)}</span>,
    },
    {
      title: '操作',
      key: 'actions',
      width: 140,
      render: (_value, record) => (
        <Space size={4}>
          <Button size="small" type="link" onClick={() => openEdit(record)}>
            编辑
          </Button>
          <Popconfirm
            title="删除功能开关"
            description="删除后不可恢复，并会写入审计。确认删除？"
            okText="删除"
            cancelText="取消"
            okButtonProps={{ danger: true }}
            onConfirm={() =>
              remove.mutate(record.key, {
                onSuccess: () => message.success(`已删除 ${record.key}，变更已写入审计`),
                onError: (error) => {
                  const detail = describeApiError(error);
                  message.error(`${detail.title}：${detail.detail}`);
                },
              })
            }
          >
            <Button size="small" type="link" danger>
              删除
            </Button>
          </Popconfirm>
        </Space>
      ),
    },
  ];

  return (
    <div>
      <PageHeader
        title="功能开关"
        description="开关按租户隔离，存放在 cp.feature_flag；支持按租户灰度。写入与删除都会落审计，可在审计日志中追溯。"
        actions={
          <Space wrap>
            <Tooltip title="重新拉取 /api/v1/feature-flags">
              <Button
                icon={<ReloadOutlined />}
                loading={flagsQuery.isFetching}
                onClick={() => void flagsQuery.refetch()}
              >
                刷新
              </Button>
            </Tooltip>
            <Button type="primary" icon={<PlusOutlined />} onClick={openCreate}>
              新建开关
            </Button>
          </Space>
        }
      />

      <Alert
        type="info"
        showIcon
        className="state-alert"
        message="真实读写接口"
        description={
          <span>
            本页调用 <code>GET/PUT/DELETE /api/v1/feature-flags</code>。每次变更都会写审计，可前往
            <Link to="/settings/audit"> 审计日志 </Link> 查看（action 为 feature.flag.update /
            feature.flag.delete）。
          </span>
        }
      />

      {flagsQuery.isError ? (
        <div className="mt16">
          <ErrorState error={flagsQuery.error} onRetry={() => void flagsQuery.refetch()} />
        </div>
      ) : null}

      <Card
        className="surface-card mt16"
        title="开关列表"
        extra={<Tag>{flagsQuery.data?.length ?? 0} 项</Tag>}
        styles={{ body: { padding: 0 } }}
      >
        <Table<FeatureFlagView>
          rowKey="key"
          columns={columns}
          dataSource={flagsQuery.data ?? []}
          loading={flagsQuery.isLoading}
          pagination={false}
          scroll={{ x: 980 }}
          locale={{
            emptyText: (
              <EmptyState
                title="暂无功能开关"
                description="当前租户还没有开关。可以新建一个开关；应用启动开关仍由环境变量控制，不受这里影响。"
                endpoint="GET /api/v1/feature-flags"
                action={
                  <Button type="primary" onClick={openCreate}>
                    新建第一个开关
                  </Button>
                }
              />
            ),
          }}
        />
      </Card>

      <Modal
        title={editing ? `编辑开关 · ${editing.key}` : '新建功能开关'}
        open={modalOpen}
        onCancel={() => setModalOpen(false)}
        onOk={() => form.submit()}
        okText="保存"
        cancelText="取消"
        confirmLoading={upsert.isPending}
        width={620}
      >
        <Form form={form} layout="vertical" onFinish={submit} requiredMark={false}>
          <Form.Item
            name="key"
            label="开关 Key"
            extra="需匹配 ^[a-z][a-z0-9._-]{1,63}$；创建后不可修改"
            rules={[
              { required: true, message: '请输入开关 key' },
              { pattern: /^[a-z][a-z0-9._-]{1,63}$/, message: 'key 需匹配 ^[a-z][a-z0-9._-]{1,63}$' },
            ]}
          >
            <Input disabled={Boolean(editing)} placeholder="例如 app.platform.enabled" />
          </Form.Item>
          <Form.Item name="enabled" label="状态" valuePropName="checked" initialValue={false}>
            <Switch checkedChildren="开" unCheckedChildren="关" />
          </Form.Item>
          <Form.Item name="config" label="配置（JSON 对象）" extra="后端以 jsonb 存储；留空等价于 {}">
            <Input.TextArea
              className="json-input"
              autoSize={{ minRows: 6, maxRows: 14 }}
              spellCheck={false}
            />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
