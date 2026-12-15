import { useEffect, useState } from 'react';
import { EditOutlined, ReloadOutlined, UserSwitchOutlined } from '@ant-design/icons';
import { App, Button, Card, Descriptions, Form, Input, Modal, Select, Space, Tag, Tooltip } from 'antd';
import { describeApiError } from '@/api/client';
import { useMe, useTenant, useUpdateTenant } from '@/api/queries';
import { DevIdentityModal } from '@/components/DevIdentityModal';
import { PageHeader } from '@/components/PageHeader';
import { ErrorState, LoadingBlock } from '@/components/StateBlocks';
import { useDevIdentity } from '@/lib/devIdentity';
import { formatDateTime, shortId } from '@/lib/format';
import { roleLabel, tenantStatusLabel } from '@/lib/labels';

interface EditFormValues {
  name: string;
  status: 'active' | 'suspended';
}

export function TenantPage() {
  const { message } = App.useApp();
  const meQuery = useMe();
  const tenantQuery = useTenant(meQuery.data?.tenantId);
  const updateTenant = useUpdateTenant();
  const identity = useDevIdentity();
  const [editOpen, setEditOpen] = useState(false);
  const [identityOpen, setIdentityOpen] = useState(false);
  const [form] = Form.useForm<EditFormValues>();

  const tenant = tenantQuery.data;

  useEffect(() => {
    if (editOpen && tenant) {
      form.setFieldsValue({
        name: tenant.name,
        status: tenant.status === 'suspended' ? 'suspended' : 'active',
      });
    }
  }, [editOpen, form, tenant]);

  const submitEdit = async (values: EditFormValues) => {
    if (!tenant) {
      return;
    }
    try {
      await updateTenant.mutateAsync({ id: tenant.id, request: values });
      message.success('租户信息已更新，变更已写入审计');
      setEditOpen(false);
    } catch (error) {
      const detail = describeApiError(error);
      message.error(`${detail.title}：${detail.detail}`);
    }
  };

  return (
    <div>
      <PageHeader
        title="租户信息"
        description="展示当前租户与 dev 身份；允许修改的字段与后端一致，仅名称与启用/停用。所有写操作会落审计。"
        actions={
          <Space wrap>
            <Tooltip title="重新拉取 /api/v1/me 与租户详情">
              <Button
                icon={<ReloadOutlined />}
                loading={meQuery.isFetching || tenantQuery.isFetching}
                onClick={() => {
                  void meQuery.refetch();
                  void tenantQuery.refetch();
                }}
              >
                刷新
              </Button>
            </Tooltip>
            <Button
              type="primary"
              icon={<EditOutlined />}
              disabled={!tenant}
              onClick={() => setEditOpen(true)}
            >
              编辑租户
            </Button>
          </Space>
        }
      />

      {meQuery.isLoading ? <LoadingBlock /> : null}
      {meQuery.isError ? <ErrorState error={meQuery.error} onRetry={() => void meQuery.refetch()} /> : null}

      {meQuery.data ? (
        <div className="settings-grid">
          <Card
            className="surface-card"
            title="当前身份"
            extra={<Tag color="purple">{meQuery.data.authMode}</Tag>}
          >
            <Descriptions
              size="small"
              column={1}
              items={[
                {
                  key: 'userId',
                  label: '用户 ID',
                  children: <span className="mono">{meQuery.data.userId}</span>,
                },
                {
                  key: 'roles',
                  label: '角色',
                  children: (
                    <Space size={6} wrap>
                      {meQuery.data.roles.length > 0 ? (
                        meQuery.data.roles.map((role) => <Tag key={role}>{roleLabel(role)}</Tag>)
                      ) : (
                        <span className="muted">无角色</span>
                      )}
                    </Space>
                  ),
                },
                {
                  key: 'scopes',
                  label: '权限范围',
                  children:
                    meQuery.data.scopes.length > 0 ? (
                      <Space size={6} wrap>
                        {meQuery.data.scopes.map((scope) => (
                          <Tag key={scope}>{scope}</Tag>
                        ))}
                      </Space>
                    ) : (
                      <span className="muted">未返回 scopes</span>
                    ),
                },
                { key: 'env', label: '环境', children: <Tag>{meQuery.data.env}</Tag> },
                {
                  key: 'tenant',
                  label: '租户标识',
                  children: `${meQuery.data.tenantName}（${meQuery.data.tenantCode}）`,
                },
              ]}
            />
            <div className="header-preview">
              <div className="header-preview-title">当前请求头</div>
              <code>X-Forge-Tenant: {identity.tenantId}</code>
              <code>X-Forge-User: {identity.userId}</code>
              <code>X-Forge-Roles: {identity.roles}</code>
              <Button size="small" icon={<UserSwitchOutlined />} onClick={() => setIdentityOpen(true)}>
                修改开发身份
              </Button>
            </div>
          </Card>

          <Card
            className="surface-card"
            title="租户详情"
            extra={<Tag>{tenantStatusLabel(tenant?.status)}</Tag>}
          >
            {tenantQuery.isLoading ? <LoadingBlock rows={6} /> : null}
            {tenantQuery.isError ? (
              <ErrorState error={tenantQuery.error} onRetry={() => void tenantQuery.refetch()} />
            ) : null}
            {tenant ? (
              <Descriptions
                size="small"
                column={2}
                items={[
                  { key: 'name', label: '名称', children: tenant.name, span: 2 },
                  { key: 'code', label: '编码', children: <span className="mono">{tenant.code}</span> },
                  {
                    key: 'status',
                    label: '状态',
                    children: (
                      <Tag color={tenant.status === 'active' ? 'green' : 'orange'}>
                        {tenantStatusLabel(tenant.status)}
                      </Tag>
                    ),
                  },
                  {
                    key: 'id',
                    label: '租户 ID',
                    children: <span className="mono">{tenant.id}</span>,
                    span: 2,
                  },
                  { key: 'isolation', label: '隔离级别', children: tenant.isolationLevel },
                  { key: 'region', label: '区域', children: tenant.region },
                  { key: 'plan', label: '套餐', children: tenant.plan },
                  { key: 'created', label: '创建时间', children: formatDateTime(tenant.createdAt) },
                  { key: 'updated', label: '更新时间', children: formatDateTime(tenant.updatedAt), span: 2 },
                ]}
              />
            ) : null}
            <div className="card-foot-note">
              当前租户 ID：<span className="mono">{shortId(tenant?.id, 18)}</span> · 修改名称或启停状态会写入
              <span className="mono"> tenant.update </span>审计
            </div>
          </Card>
        </div>
      ) : null}

      <Card className="surface-card mt16" title="联调说明">
        <ul className="plain-list">
          <li>
            本地默认身份来自 <code>forge-api</code> 的种子数据，可通过顶部「开发身份」或上方按钮切换
            <code> X-Forge-Tenant / X-Forge-User / X-Forge-Roles</code>。
          </li>
          <li>
            P0 后端未启用 Spring Security，dev 模式下这三个请求头即为身份来源；生产必须切换 JWT + RBAC。
          </li>
          <li>
            当前页面真实调用 <code>GET /api/v1/me</code>、<code>GET /api/v1/tenants/{'{id}'}</code> 与
            <code> PATCH /api/v1/tenants/{'{id}'}</code>；不展示模拟租户。
          </li>
        </ul>
      </Card>

      <Modal
        title="编辑租户信息"
        open={editOpen}
        onCancel={() => setEditOpen(false)}
        onOk={() => form.submit()}
        confirmLoading={updateTenant.isPending}
        okText="保存"
        cancelText="取消"
      >
        <Form form={form} layout="vertical" onFinish={submitEdit} requiredMark={false}>
          <Form.Item
            name="name"
            label="租户名称"
            rules={[
              { required: true, message: '请输入租户名称' },
              { max: 128, message: '名称长度需在 1-128 之间' },
            ]}
          >
            <Input placeholder="例如：示例科技" />
          </Form.Item>
          <Form.Item name="status" label="状态" rules={[{ required: true }]}>
            <Select
              options={[
                { value: 'active', label: '启用' },
                { value: 'suspended', label: '停用' },
              ]}
            />
          </Form.Item>
        </Form>
      </Modal>

      <DevIdentityModal open={identityOpen} onClose={() => setIdentityOpen(false)} />
    </div>
  );
}
