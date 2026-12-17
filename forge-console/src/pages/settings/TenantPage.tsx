import { useEffect, useState } from 'react';
import { EditOutlined, ReloadOutlined } from '@ant-design/icons';
import { App, Button, Card, Descriptions, Form, Input, Modal, Select, Space, Tag, Tooltip } from 'antd';
import { describeApiError } from '@/api/client';
import { useMe, useTenant, useUpdateTenant } from '@/api/queries';
import { PageHeader } from '@/components/PageHeader';
import { ErrorState, LoadingBlock } from '@/components/StateBlocks';
import { formatDateTime, shortId } from '@/lib/format';
import { authMethodLabel, roleLabel, tenantStatusLabel } from '@/lib/labels';

interface EditFormValues {
  name: string;
  status: 'active' | 'suspended';
}

export function TenantPage() {
  const { message } = App.useApp();
  const meQuery = useMe();
  const tenantQuery = useTenant(meQuery.data?.tenantId);
  const updateTenant = useUpdateTenant();
  const [editOpen, setEditOpen] = useState(false);
  const [form] = Form.useForm<EditFormValues>();

  const tenant = tenantQuery.data;
  const canEdit = Boolean(
    meQuery.data?.roles.includes('tenant_owner') || meQuery.data?.roles.includes('tenant_admin'),
  );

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
        description="展示当前登录身份与租户；仅租户所有者/管理员可修改名称与启停状态，所有写操作落审计。"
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
              disabled={!tenant || !canEdit}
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
            extra={<Tag color="blue">{meQuery.data.authMode}</Tag>}
          >
            <Descriptions
              size="small"
              column={1}
              items={[
                {
                  key: 'user',
                  label: '用户',
                  children: meQuery.data.displayName ?? meQuery.data.userId,
                },
                {
                  key: 'email',
                  label: '邮箱',
                  children: meQuery.data.email ?? <span className="muted">未提供</span>,
                },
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
                  key: 'authMethod',
                  label: '登录方式',
                  children: authMethodLabel(meQuery.data.authMethod),
                },
                { key: 'env', label: '环境', children: <Tag>{meQuery.data.env}</Tag> },
                {
                  key: 'tenant',
                  label: '租户标识',
                  children: `${meQuery.data.tenantName}（${meQuery.data.tenantCode}）`,
                },
              ]}
            />
            <div className="card-foot-note">
              会话由 HttpOnly Cookie 承载，浏览器脚本无法读取；跨租户访问由后端 RLS 与角色校验拒绝。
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

      <Card className="surface-card mt16" title="鉴权说明">
        <ul className="plain-list">
          <li>
            登录成功后由 <code>forge-api</code> 下发 HttpOnly + SameSite=Lax 会话 Cookie；浏览器自动携带会话，
            写请求通过可读的 CSRF Cookie 与请求头双提交校验。
          </li>
          <li>
            当前租户由登录会话决定，切换租户需要重新登录；跨租户访问由后端租户隔离与角色校验拦截，
            越权操作返回 403。
          </li>
          <li>
            当前页面真实调用 <code>GET /api/v1/me</code>、<code>GET /api/v1/tenants/{'{id}'}</code> 与
            <code> PATCH /api/v1/tenants/{'{id}'}</code>；写操作需要租户所有者或管理员角色。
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
    </div>
  );
}
