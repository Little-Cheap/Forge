import { useEffect } from 'react';
import type { ReactNode } from 'react';
import { Button, Result, Spin } from 'antd';
import { Navigate, useLocation, useNavigate } from 'react-router-dom';
import { ApiError, describeApiError } from '@/api/client';
import { useMe } from '@/api/queries';

/**
 * 路由守卫：未登录跳转登录页，其他错误展示可重试状态。
 * 同时监听全局 401 事件，会话过期时把任意页面拉回登录页。
 */
export function RequireAuth({ children }: { children: ReactNode }) {
  const meQuery = useMe();
  const navigate = useNavigate();
  const location = useLocation();

  useEffect(() => {
    const handler = () => {
      navigate('/login', {
        replace: true,
        state: { from: `${location.pathname}${location.search}` },
      });
    };
    window.addEventListener('forge:unauthorized', handler);
    return () => window.removeEventListener('forge:unauthorized', handler);
  }, [location.pathname, location.search, navigate]);

  if (meQuery.isLoading) {
    return (
      <div className="auth-loading">
        <Spin size="large" />
        <span>正在校验登录状态…</span>
      </div>
    );
  }

  if (meQuery.isError) {
    if (meQuery.error instanceof ApiError && meQuery.error.status === 401) {
      return (
        <Navigate
          to="/login"
          replace
          state={{ from: `${location.pathname}${location.search}` }}
        />
      );
    }
    const detail = describeApiError(meQuery.error);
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

  return <>{children}</>;
}
