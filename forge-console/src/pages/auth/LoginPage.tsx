import { useState } from 'react';
import {
  LockOutlined,
  MailOutlined,
  SafetyCertificateOutlined,
  TeamOutlined,
} from '@ant-design/icons';
import { Alert, Button, Card, Divider, Form, Input, Result, Spin } from 'antd';
import { Navigate, useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import { describeApiError } from '@/api/client';
import { useAuthConfig, useLocalLogin, useMe } from '@/api/queries';
import type { LocalLoginRequest } from '@/api/types';
import { safeReturnTo } from '@/lib/access';

type LoginFormValues = LocalLoginRequest;

interface LoginLocationState {
  from?: unknown;
}

export function LoginPage() {
  const location = useLocation();
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const meQuery = useMe();
  const authConfigQuery = useAuthConfig();
  const localLogin = useLocalLogin();
  const [form] = Form.useForm<LoginFormValues>();
  const [submitError, setSubmitError] = useState<string | null>(null);

  const locationState = location.state as LoginLocationState | null;
  const returnTo = safeReturnTo(locationState?.from);
  const queryError = searchParams.get('error');

  if (meQuery.isLoading) {
    return (
      <div className="auth-loading">
        <Spin size="large" />
        <span>正在校验登录状态…</span>
      </div>
    );
  }

  if (meQuery.data) {
    return <Navigate to={returnTo} replace />;
  }

  if (meQuery.isError) {
    const detail = describeApiError(meQuery.error);
    if (detail.status !== 401) {
      return (
        <Result
          className="auth-error"
          status="warning"
          title="无法获取登录状态"
          subTitle={detail.detail}
          extra={
            <Button type="primary" onClick={() => void meQuery.refetch()}>
              重试
            </Button>
          }
        />
      );
    }
  }

  if (authConfigQuery.isLoading) {
    return (
      <div className="auth-loading">
        <Spin size="large" />
        <span>正在加载登录方式…</span>
      </div>
    );
  }

  if (authConfigQuery.isError || !authConfigQuery.data) {
    const detail = authConfigQuery.error
      ? describeApiError(authConfigQuery.error)
      : { detail: '认证服务未返回配置' };
    return (
      <Result
        className="auth-error"
        status="warning"
        title="无法加载登录配置"
        subTitle={detail.detail}
        extra={
          <Button type="primary" onClick={() => void authConfigQuery.refetch()}>
            重试
          </Button>
        }
      />
    );
  }

  const config = authConfigQuery.data;
  const showTenantField = config.localLoginEnabled || config.oidcEnabled;

  const submitLocalLogin = async (values: LoginFormValues) => {
    setSubmitError(null);
    try {
      await localLogin.mutateAsync(values);
      navigate(returnTo, { replace: true });
    } catch (error) {
      const detail = describeApiError(error);
      setSubmitError(`${detail.title}：${detail.detail}`);
    }
  };

  const continueWithOidc = async () => {
    try {
      const values = await form.validateFields(['tenantCode']);
      const tenantCode = values.tenantCode?.trim() || config.defaultTenantCode;
      const params = new URLSearchParams({
        tenant: tenantCode,
        redirect: returnTo,
      });
      window.location.assign(`/api/v1/auth/oidc/authorize?${params.toString()}`);
    } catch {
      // 表单校验失败时由字段自身展示错误。
    }
  };

  return (
    <main className="auth-page">
      <section className="auth-brand-panel" aria-label="Forge 企业智能体平台">
        <div className="auth-brand-mark">F</div>
        <div className="auth-brand-name">Forge</div>
        <p>让企业应用、知识问答与智能体协作安全地进入真实业务流程。</p>
      </section>

      <Card className="auth-login" bordered={false}>
        <div className="auth-login-head">
          <h1>登录 Forge 控制台</h1>
          <p>使用企业账号或本地演示账号继续</p>
        </div>

        {queryError ? (
          <Alert
            className="auth-alert"
            type="error"
            showIcon
            message="登录未完成"
            description={queryError}
          />
        ) : null}
        {submitError ? (
          <Alert
            className="auth-alert"
            type="error"
            showIcon
            message="登录失败"
            description={submitError}
            closable
            onClose={() => setSubmitError(null)}
          />
        ) : null}

        {config.localLoginEnabled ? (
          <Form<LoginFormValues>
            form={form}
            layout="vertical"
            requiredMark={false}
            initialValues={{ tenantCode: config.defaultTenantCode }}
            onFinish={submitLocalLogin}
            onValuesChange={() => setSubmitError(null)}
          >
            <Form.Item
              name="tenantCode"
              label="租户编码"
              rules={[{ required: true, whitespace: true, message: '请输入租户编码' }]}
            >
              <Input
                autoComplete="organization"
                prefix={<TeamOutlined />}
                placeholder="例如：forge-demo"
              />
            </Form.Item>
            <Form.Item
              name="email"
              label="邮箱"
              rules={[
                { required: true, whitespace: true, message: '请输入邮箱' },
                { type: 'email', message: '请输入有效邮箱地址' },
              ]}
            >
              <Input autoComplete="username" prefix={<MailOutlined />} placeholder="name@example.com" />
            </Form.Item>
            <Form.Item
              name="password"
              label="密码"
              rules={[{ required: true, message: '请输入密码' }]}
            >
              <Input.Password
                autoComplete="current-password"
                prefix={<LockOutlined />}
                placeholder="请输入密码"
              />
            </Form.Item>
            <Button
              className="auth-submit"
              type="primary"
              htmlType="submit"
              size="large"
              loading={localLogin.isPending}
            >
              登录
            </Button>
          </Form>
        ) : config.oidcEnabled ? (
          <Form<LoginFormValues>
            form={form}
            layout="vertical"
            requiredMark={false}
            initialValues={{ tenantCode: config.defaultTenantCode }}
            onFinish={() => void continueWithOidc()}
          >
            <Form.Item
              name="tenantCode"
              label="租户编码"
              rules={[{ required: true, whitespace: true, message: '请输入租户编码' }]}
            >
              <Input autoComplete="organization" prefix={<TeamOutlined />} />
            </Form.Item>
          </Form>
        ) : null}

        {config.oidcEnabled ? (
          <>
            {config.localLoginEnabled ? <Divider plain>或</Divider> : null}
            <Button
              className="auth-oidc"
              size="large"
              icon={<SafetyCertificateOutlined />}
              onClick={() => void continueWithOidc()}
            >
              使用{config.oidcDisplayName || '企业 SSO'}登录
            </Button>
          </>
        ) : null}

        {!config.localLoginEnabled && !config.oidcEnabled ? (
          <Alert
            type="info"
            showIcon
            message="当前未启用任何登录方式，请联系租户管理员。"
          />
        ) : null}

        {showTenantField ? (
          <div className="auth-footnote">登录状态由 HttpOnly 会话 Cookie 安全维护。</div>
        ) : null}
      </Card>
    </main>
  );
}
