import { useEffect } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { App, Alert, Button, Form, Input, Modal, Space } from 'antd';
import { resetDevIdentity, setDevIdentity, useDevIdentity } from '@/lib/devIdentity';

const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

interface IdentityFormValues {
  tenantId: string;
  userId: string;
  roles: string;
}

interface DevIdentityModalProps {
  open: boolean;
  onClose: () => void;
}

export function DevIdentityModal({ open, onClose }: DevIdentityModalProps) {
  const [form] = Form.useForm<IdentityFormValues>();
  const identity = useDevIdentity();
  const queryClient = useQueryClient();
  const { message } = App.useApp();

  useEffect(() => {
    if (open) {
      form.setFieldsValue(identity);
    }
  }, [form, identity, open]);

  const applyIdentity = (values: IdentityFormValues) => {
    setDevIdentity(values);
    queryClient.clear();
    message.success('已切换开发身份，查询缓存已清空');
    onClose();
  };

  const handleReset = () => {
    const defaults = resetDevIdentity();
    form.setFieldsValue(defaults);
    queryClient.clear();
    message.success('已恢复本地默认身份');
    onClose();
  };

  return (
    <Modal
      title="开发态身份（X-Forge-* 请求头）"
      open={open}
      onCancel={onClose}
      width={560}
      footer={
        <Space>
          <Button onClick={handleReset}>恢复默认</Button>
          <Button onClick={onClose}>取消</Button>
          <Button type="primary" onClick={() => form.submit()}>
            应用身份
          </Button>
        </Space>
      }
    >
      <Alert
        type="warning"
        showIcon
        style={{ marginBottom: 16 }}
        message="仅 forge.auth.mode=dev 生效"
        description="生产环境由 JWT + RBAC 注入租户上下文。这里的请求头只用于本地联调，修改后会重新加载全部查询。"
      />
      <Form form={form} layout="vertical" onFinish={applyIdentity} requiredMark={false}>
        <Form.Item
          name="tenantId"
          label="X-Forge-Tenant"
          rules={[
            { required: true, message: '请输入租户 UUID' },
            { pattern: UUID_PATTERN, message: '请输入合法 UUID' },
          ]}
        >
          <Input placeholder="018f0000-0000-7000-8000-000000000001" />
        </Form.Item>
        <Form.Item
          name="userId"
          label="X-Forge-User"
          rules={[
            { required: true, message: '请输入用户 UUID' },
            { pattern: UUID_PATTERN, message: '请输入合法 UUID' },
          ]}
        >
          <Input placeholder="018f0000-0000-7000-8000-000000000101" />
        </Form.Item>
        <Form.Item
          name="roles"
          label="X-Forge-Roles"
          extra="多个角色使用英文逗号分隔，例如 tenant_admin,agent_developer"
          rules={[{ required: true, message: '至少填写一个角色' }]}
        >
          <Input placeholder="tenant_admin,agent_developer" />
        </Form.Item>
      </Form>
    </Modal>
  );
}
