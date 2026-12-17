import type { ReactNode } from 'react';
import { Button, Result, Spin } from 'antd';
import { useNavigate } from 'react-router-dom';
import { describeApiError } from '@/api/client';
import { useMe } from '@/api/queries';
import { hasAnyRole } from '@/lib/access';

/** 前端菜单/路由可见性控制；真正的授权仍由后端强制执行。 */
export function RequireRole({
  roles,
  children,
}: {
  roles: readonly string[];
  children: ReactNode;
}) {
  const meQuery = useMe();
  const navigate = useNavigate();

  if (meQuery.isLoading) {
    return (
      <div className="auth-loading">
        <Spin size="large" />
        <span>正在校验访问权限…</span>
      </div>
    );
  }

  if (meQuery.isError || !meQuery.data) {
    const detail = meQuery.error
      ? describeApiError(meQuery.error)
      : { detail: '未获取到当前用户身份' };
    return (
      <Result
        className="auth-error"
        status="warning"
        title="无法校验访问权限"
        subTitle={detail.detail}
        extra={
          <Button type="primary" onClick={() => void meQuery.refetch()}>
            重试
          </Button>
        }
      />
    );
  }

  if (!hasAnyRole(meQuery.data, roles)) {
    return (
      <Result
        className="auth-error"
        status="403"
        title="403"
        subTitle="抱歉，当前角色无权访问此管理页面。如需开通权限，请联系租户管理员。"
        extra={
          <Button type="primary" onClick={() => navigate('/ask', { replace: true })}>
            返回工作台
          </Button>
        }
      />
    );
  }

  return <>{children}</>;
}
