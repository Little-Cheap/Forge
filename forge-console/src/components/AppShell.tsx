import {
  ApiOutlined,
  ApartmentOutlined,
  AppstoreOutlined,
  AuditOutlined,
  BankOutlined,
  BellOutlined,
  BookOutlined,
  ContainerOutlined,
  ControlOutlined,
  DashboardOutlined,
  ExperimentOutlined,
  FileSearchOutlined,
  FileTextOutlined,
  LogoutOutlined,
  MessageOutlined,
  NodeIndexOutlined,
  PlayCircleOutlined,
  RobotOutlined,
  SafetyCertificateOutlined,
  SearchOutlined,
} from '@ant-design/icons';
import { Alert, App, Avatar, Breadcrumb, Button, Input, Layout, Menu, Tag, Tooltip } from 'antd';
import type { MenuProps } from 'antd';
import { Outlet, useLocation, useNavigate } from 'react-router-dom';
import { describeApiError } from '@/api/client';
import { useLogout, useMe } from '@/api/queries';
import {
  AUDIT_READER_ROLES,
  CHANNEL_ADMIN_ROLES,
  TENANT_ADMIN_ROLES,
  hasAnyRole,
} from '@/lib/access';
import { authMethodLabel, roleLabel } from '@/lib/labels';

const { Sider, Header, Content } = Layout;

const BASE_NAV_ITEMS: NonNullable<MenuProps['items']> = [
  {
    type: 'group',
    label: '业务',
    children: [
      { key: '/apps', icon: <AppstoreOutlined />, label: '应用' },
      { key: '/ask', icon: <MessageOutlined />, label: '问答' },
      { key: '/service/tickets', icon: <ContainerOutlined />, label: '工单' },
    ],
  },
  {
    type: 'group',
    label: '智能体',
    children: [
      { key: '/agents', icon: <RobotOutlined />, label: 'Agent 工作室' },
      { key: '/teams', icon: <ApartmentOutlined />, label: '团队编排' },
      { key: '/runs', icon: <PlayCircleOutlined />, label: '运行记录' },
    ],
  },
  {
    type: 'group',
    label: '流程编排',
    children: [
      { key: '/workflows', icon: <NodeIndexOutlined />, label: '流程列表' },
      { key: '/workflows/runs', icon: <PlayCircleOutlined />, label: '流程运行与轨迹' },
    ],
  },
  {
    type: 'group',
    label: '工具治理',
    children: [
      { key: '/mcp/servers', icon: <ApiOutlined />, label: 'MCP 服务' },
      { key: '/mcp/approvals', icon: <SafetyCertificateOutlined />, label: '审批队列' },
      { key: '/mcp/invocations', icon: <FileSearchOutlined />, label: '调用日志' },
    ],
  },
  {
    type: 'group',
    label: '知识',
    children: [{ key: '/knowledge', icon: <BookOutlined />, label: '知识库' }],
  },
  {
    type: 'group',
    label: '洞察',
    children: [
      { key: '/analytics/quality', icon: <DashboardOutlined />, label: '质量看板' },
      { key: '/analytics/reports', icon: <FileTextOutlined />, label: '报表中心' },
    ],
  },
];

const FUTURE_NAV_GROUP: NonNullable<MenuProps['items']>[number] = {
  type: 'group',
  label: '后续期次',
  children: [
    {
      key: 'future-eval',
      icon: <ExperimentOutlined />,
      disabled: true,
      label: (
        <span className="nav-label">
          评测与发布 <span className="nav-tag">P6</span>
        </span>
      ),
    },
  ],
};

const SELECTED_PREFIXES = [
  '/workflows/runs',
  '/workflows',
  '/mcp/servers',
  '/mcp/approvals',
  '/mcp/invocations',
  '/service/tickets',
  '/settings/tenant',
  '/settings/channels',
  '/settings/audit',
  '/settings/feature-flags',
  '/analytics/quality',
  '/analytics/reports',
  '/knowledge',
  '/agents',
  '/teams',
  '/runs',
  '/apps',
  '/ask',
];

function selectedKey(pathname: string): string {
  return SELECTED_PREFIXES.find((prefix) => pathname.startsWith(prefix)) ?? pathname;
}

function crumbs(pathname: string): string[] {
  if (pathname.startsWith('/workflows/runs/')) {
    return ['流程编排', '流程运行与轨迹', '追踪'];
  }
  if (pathname.startsWith('/workflows/runs')) {
    return ['流程编排', '流程运行与轨迹'];
  }
  if (pathname.startsWith('/workflows/')) {
    return ['流程编排', '表单式编排器'];
  }
  if (pathname.startsWith('/workflows')) {
    return ['流程编排', '流程列表'];
  }
  if (pathname.startsWith('/mcp/servers')) {
    return ['工具治理', 'MCP 服务与工具'];
  }
  if (pathname.startsWith('/mcp/approvals')) {
    return ['工具治理', '审批队列'];
  }
  if (pathname.startsWith('/mcp/invocations')) {
    return ['工具治理', '调用日志'];
  }
  if (pathname.startsWith('/service/tickets/')) {
    return ['客服', '工单', '详情'];
  }
  if (pathname.startsWith('/service/tickets')) {
    return ['客服', '工单工作台'];
  }
  if (pathname.startsWith('/settings/tenant')) {
    return ['设置', '租户信息'];
  }
  if (pathname.startsWith('/settings/channels')) {
    return ['设置', '渠道配置'];
  }
  if (pathname.startsWith('/settings/audit')) {
    return ['设置', '审计日志'];
  }
  if (pathname.startsWith('/settings/feature-flags')) {
    return ['设置', '功能开关'];
  }
  if (pathname.startsWith('/knowledge')) {
    return ['知识', '知识库'];
  }
  if (pathname.startsWith('/analytics/quality')) {
    return ['洞察', '质量看板'];
  }
  if (pathname.startsWith('/analytics/reports')) {
    return ['洞察', '报表中心'];
  }
  if (pathname.startsWith('/agents')) {
    return ['智能体', 'Agent 工作室'];
  }
  if (pathname.startsWith('/teams')) {
    return ['智能体', '团队编排'];
  }
  if (pathname.startsWith('/runs/')) {
    return ['智能体', '运行记录', '追踪'];
  }
  if (pathname.startsWith('/runs')) {
    return ['智能体', '运行记录'];
  }
  if (pathname.startsWith('/apps/')) {
    return ['业务', '应用', '详情'];
  }
  if (pathname.startsWith('/apps')) {
    return ['业务', '应用'];
  }
  if (pathname.startsWith('/ask')) {
    return ['工作台', '问答'];
  }
  return ['Forge'];
}

export function AppShell() {
  const location = useLocation();
  const navigate = useNavigate();
  const { message } = App.useApp();
  const meQuery = useMe();
  const logout = useLogout();
  const me = meQuery.data;
  const trail = crumbs(location.pathname);
  const meError = meQuery.isError ? describeApiError(meQuery.error) : null;
  const avatarText = (me?.displayName || me?.email || '用').slice(0, 1).toUpperCase();
  const canManageTenant = hasAnyRole(me, TENANT_ADMIN_ROLES);
  const canManageChannels = hasAnyRole(me, CHANNEL_ADMIN_ROLES);
  const canReadAudit = hasAnyRole(me, AUDIT_READER_ROLES);

  const managementItems: NonNullable<MenuProps['items']> = [];
  if (canManageTenant) {
    managementItems.push(
      { key: '/settings/tenant', icon: <BankOutlined />, label: '租户信息' },
      { key: '/settings/feature-flags', icon: <ControlOutlined />, label: '功能开关' },
    );
  }
  if (canManageChannels) {
    managementItems.push({ key: '/settings/channels', icon: <ApiOutlined />, label: '渠道配置' });
  }
  if (canReadAudit) {
    managementItems.push({ key: '/settings/audit', icon: <AuditOutlined />, label: '审计日志' });
  }

  const navItems: MenuProps['items'] = [
    ...BASE_NAV_ITEMS,
    ...(managementItems.length > 0
      ? [{ type: 'group' as const, label: '管理', children: managementItems }]
      : []),
    FUTURE_NAV_GROUP,
  ];

  const handleLogout = async () => {
    try {
      await logout.mutateAsync();
      navigate('/login', { replace: true });
    } catch (error) {
      const detail = describeApiError(error);
      // 会话已经失效时直接回到登录页，避免停留在错误提示上。
      if (detail.status === 401) {
        navigate('/login', { replace: true });
        return;
      }
      message.error(`退出失败：${detail.detail}`);
    }
  };

  return (
    <Layout className="app-shell">
      <Sider width={236} className="app-sidebar" theme="dark">
        <div className="brand">
          <div className="brand-mark">F</div>
          <div>
            <div className="brand-name">Forge</div>
            <div className="brand-sub">Enterprise Agent Platform</div>
          </div>
        </div>

        <Tooltip title={meError ? meError.detail : '当前登录会话所属租户'}>
          <div className={`tenant-chip${meError ? ' is-error' : ''}`}>
            <BankOutlined />
            <div className="tenant-copy">
              <b>{me?.tenantName ?? (meQuery.isLoading ? '加载租户…' : '身份获取失败')}</b>
              <span>{me?.tenantCode ?? '—'}</span>
            </div>
            <Tag className="env-tag" bordered={false}>
              {me?.env ?? 'local'}
            </Tag>
          </div>
        </Tooltip>

        <Menu
          className="app-nav"
          theme="dark"
          mode="inline"
          items={navItems}
          selectedKeys={[selectedKey(location.pathname)]}
          onClick={({ key }) => {
            if (key.startsWith('/')) {
              navigate(key);
            }
          }}
        />

        <div className="side-foot">
          <div>V1 控制台 · 企业智能体平台</div>
          <div>应用生成、部署、问答、工单、报表、多智能体与流程编排已接入真实接口</div>
        </div>
      </Sider>

      <Layout className="app-main">
        <Header className="app-topbar">
          <Breadcrumb
            items={trail.map((item, index) => ({
              title: index === trail.length - 1 ? <b>{item}</b> : item,
            }))}
          />
          <Tooltip title="全局搜索接口尚未接入">
            <Input
              className="top-search"
              prefix={<SearchOutlined />}
              placeholder="搜索知识、工单号、会话（待接入）"
              disabled
            />
          </Tooltip>
          <div className="top-actions">
            <Tooltip
              title={me ? `${me.userId} · ${me.roles.map(roleLabel).join('、')}` : '身份加载中'}
            >
              <Avatar className="avatar">{avatarText}</Avatar>
            </Tooltip>
            <div className="user-summary">
              <b>{me?.displayName || me?.email || '当前用户'}</b>
              <span>{me?.email || me?.userId || '正在加载身份…'}</span>
            </div>
            {me ? (
              <Tag color={me.authMethod === 'oidc' ? 'purple' : 'blue'} bordered={false}>
                {authMethodLabel(me.authMethod)}
              </Tag>
            ) : null}
            <Button
              icon={<LogoutOutlined />}
              loading={logout.isPending}
              onClick={() => void handleLogout()}
            >
              退出
            </Button>
            <Tooltip title="通知中心尚未接入">
              <Button icon={<BellOutlined />} disabled aria-label="通知" />
            </Tooltip>
          </div>
        </Header>

        <Content className="app-content">
          {meError ? (
            <Alert
              className="shell-alert"
              type="warning"
              showIcon
              message="当前身份加载失败，依赖 /api/v1/me 的管理页可能不可用"
              description={meError.detail}
              action={
                <Button size="small" onClick={() => void meQuery.refetch()}>
                  重试
                </Button>
              }
            />
          ) : null}
          <Outlet />
        </Content>
      </Layout>
    </Layout>
  );
}
