import { useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { ArrowRightOutlined, ReloadOutlined, UserAddOutlined } from '@ant-design/icons';
import { Alert, App, Button, Card, Select, Space, Table, Tag } from 'antd';
import type { TableColumnsType } from 'antd';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState } from '@/components/StateBlocks';
import { useAssignTicket, useMe, useTicketStats, useTickets } from '@/api/queries';
import type {
  TicketPriority,
  TicketQueue,
  TicketSource,
  TicketStatus,
  TicketType,
  TicketView,
} from '@/api/types';
import {
  TICKET_PRIORITY_COLORS,
  TICKET_STATUS_COLORS,
  ticketSourceLabel,
  ticketStatusLabel,
  ticketTypeLabel,
} from '@/lib/labels';
import { formatRelative } from '@/lib/format';

const STAFF_ROLES = new Set(['operator', 'service_agent', 'tenant_admin', 'tenant_owner']);
const ADMIN_ROLES = new Set(['tenant_admin', 'tenant_owner']);

const QUEUES: Array<{ key: TicketQueue; label: string; desc: string; staffOnly: boolean }> = [
  { key: 'mine', label: '我的待办', desc: '指派给我；普通用户为本人提交', staffOnly: false },
  { key: 'unassigned', label: '未指派', desc: '已进入队列，等待领取', staffOnly: true },
  { key: 'overdue', label: '已超时', desc: '超过解决 SLA 且未关闭', staffOnly: false },
  { key: 'all', label: '全部工单', desc: '租户内全部工单', staffOnly: true },
];

const STATUS_OPTIONS: TicketStatus[] = [
  'pending',
  'in_progress',
  'pending_approval',
  'pending_confirm',
  'resolved',
  'closed',
  'transferred',
];
const PRIORITY_OPTIONS: TicketPriority[] = ['P0', 'P1', 'P2', 'P3'];
const TYPE_OPTIONS: TicketType[] = ['consult', 'incident', 'complaint', 'request', 'other'];
const SOURCE_OPTIONS: TicketSource[] = ['web_ask', 'feishu_dm', 'feishu_group', 'manual'];

function formatDuration(seconds: number): string {
  const total = Math.max(0, Math.floor(seconds));
  const days = Math.floor(total / 86400);
  const hours = Math.floor((total % 86400) / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  if (days > 0) {
    return `${days}天${hours}时`;
  }
  if (hours > 0) {
    return `${hours}时${minutes}分`;
  }
  return `${minutes}分`;
}

function slaText(ticket: TicketView): string {
  if (ticket.resolveRemainingSeconds === null) {
    return ticket.resolvedAt ? '已解决' : '—';
  }
  if (ticket.resolveRemainingSeconds < 0) {
    return `超时 ${formatDuration(-ticket.resolveRemainingSeconds)}`;
  }
  return formatDuration(ticket.resolveRemainingSeconds);
}

export function TicketsPage() {
  const { message: toast } = App.useApp();
  const navigate = useNavigate();
  const me = useMe();
  const staff = Boolean(me.data?.roles.some((role) => STAFF_ROLES.has(role)));
  const admin = Boolean(me.data?.roles.some((role) => ADMIN_ROLES.has(role)));

  const [queue, setQueue] = useState<TicketQueue>('mine');
  const [status, setStatus] = useState<TicketStatus | ''>('');
  const [priority, setPriority] = useState<TicketPriority | ''>('');
  const [type, setType] = useState<TicketType | ''>('');
  const [source, setSource] = useState<TicketSource | ''>('');
  const [sort, setSort] = useState<'sla' | 'updated'>('sla');
  const [tokens, setTokens] = useState<Array<string | undefined>>([undefined]);

  const pageToken = tokens[tokens.length - 1];
  const query = useMemo(
    () => ({ queue, status, priority, type, source, sort, pageSize: 20, pageToken }),
    [queue, status, priority, type, source, sort, pageToken],
  );
  const ticketsQuery = useTickets(query);
  const statsQuery = useTicketStats();
  const assignTicket = useAssignTicket();

  const resetPaging = () => setTokens([undefined]);
  const changeQueue = (value: TicketQueue) => {
    setQueue(value);
    resetPaging();
  };

  const claim = async (ticket: TicketView) => {
    if (!me.data?.userId) {
      return;
    }
    try {
      await assignTicket.mutateAsync({
        ticketId: ticket.id,
        request: { assigneeId: me.data.userId },
      });
      toast.success(`已领取 ${ticket.ticketNo}`);
    } catch (error) {
      toast.error(`领取失败：${(error as { detail?: string }).detail ?? '请稍后重试'}`);
    }
  };

  const stats = statsQuery.data;
  const items = ticketsQuery.data?.items ?? [];
  const total = ticketsQuery.data?.total ?? 0;

  const columns: TableColumnsType<TicketView> = [
    {
      title: '工单',
      key: 'ticket',
      width: 340,
      render: (_value, ticket) => (
        <div>
          <div className="mono-cell">{ticket.ticketNo}</div>
          <div style={{ fontWeight: 600 }}>{ticket.title}</div>
        </div>
      ),
    },
    { title: '类型', key: 'type', width: 80, render: (_v, t) => ticketTypeLabel(t.type) },
    {
      title: '优先级',
      key: 'priority',
      width: 84,
      render: (_v, t) => <Tag color={TICKET_PRIORITY_COLORS[t.priority]}>{t.priority}</Tag>,
    },
    {
      title: '状态',
      key: 'status',
      width: 100,
      render: (_v, t) => <Tag color={TICKET_STATUS_COLORS[t.status]}>{ticketStatusLabel(t.status)}</Tag>,
    },
    { title: '提交人', key: 'requester', width: 110, render: (_v, t) => t.requesterName },
    {
      title: '处理人',
      key: 'assignee',
      width: 110,
      render: (_v, t) => t.assigneeName ?? <span className="muted">未指派</span>,
    },
    {
      title: 'SLA 剩余',
      key: 'sla',
      width: 130,
      render: (_v, t) => (
        <span style={{ color: t.resolveBreached ? 'var(--red)' : undefined }}>{slaText(t)}</span>
      ),
    },
    {
      title: '更新时间',
      key: 'updatedAt',
      width: 120,
      render: (_v, t) => formatRelative(t.updatedAt),
    },
    {
      title: '操作',
      key: 'actions',
      width: 100,
      render: (_v, t) =>
        staff && !t.assigneeId && t.status === 'pending' ? (
          <Button
            size="small"
            icon={<UserAddOutlined />}
            loading={assignTicket.isPending}
            onClick={(event) => {
              event.stopPropagation();
              void claim(t);
            }}
          >
            领取
          </Button>
        ) : (
          <Button
            size="small"
            type="link"
            icon={<ArrowRightOutlined />}
            onClick={(event) => {
              event.stopPropagation();
              navigate(`/service/tickets/${t.id}`);
            }}
          >
            详情
          </Button>
        ),
    },
  ];

  return (
    <div>
      <PageHeader
        title="工单工作台"
        description="按 SLA 解决时限升序展示；超时工单标红。普通用户只看自己提交的工单，坐席与管理员可领取、指派与流转。"
        actions={
          <Space wrap>
            <Button icon={<ReloadOutlined />} onClick={() => void ticketsQuery.refetch()}>
              刷新
            </Button>
            <Button type="primary" onClick={() => navigate('/ask')}>
              去问答转人工
            </Button>
          </Space>
        }
      />

      {!staff ? (
        <Alert
          className="state-alert"
          type="info"
          showIcon
          message="当前是普通用户视图"
          description="只展示你本人提交的工单；指派、状态流转与内部备注需要坐席（operator / service_agent）或租户管理员角色。"
        />
      ) : null}

      <div className="stat-grid mt16">
        <div className="stat">
          <div className="k">待处理</div>
          <div className="v">{stats ? stats.pending : '—'}</div>
          <div className="d">状态为待处理，含已指派未开始</div>
        </div>
        <div className="stat">
          <div className="k">已超时</div>
          <div className="v">{stats ? stats.overdue : '—'}</div>
          <div className="d">超过解决 SLA 且未关闭</div>
        </div>
        <div className="stat">
          <div className="k">今日解决</div>
          <div className="v">{stats ? stats.resolvedToday : '—'}</div>
          <div className="d">今日进入已解决/已关闭</div>
        </div>
        <div className="stat">
          <div className="k">平均首次响应</div>
          <div className="v">
            {stats?.avgFirstResponseMinutes != null ? `${stats.avgFirstResponseMinutes} 分` : '—'}
          </div>
          <div className="d">近 30 天，仅统计已响应工单</div>
        </div>
      </div>

      <div className="tickets-layout mt16">
        <Card className="surface-card" title="队列" styles={{ body: { padding: 8 } }}>
          <div className="queue-list">
            {QUEUES.filter((item) => staff || !item.staffOnly).map((item) => (
              <button
                key={item.key}
                type="button"
                className={`queue-item${queue === item.key ? ' active' : ''}`}
                onClick={() => changeQueue(item.key)}
              >
                <span className="queue-label">
                  {item.label}
                  {item.key === queue ? <span className="queue-count">{total}</span> : null}
                </span>
                <span className="queue-desc">{item.desc}</span>
              </button>
            ))}
          </div>
          <div className="card-foot-note">SLA：P0 30 分 / P1 2 时 / P2 8 时 / P3 24 时（首次响应）</div>
        </Card>

        <Card
          className="surface-card"
          title="工单列表"
          extra={
            <Space wrap size={8}>
              <Select
                size="small"
                value={status || undefined}
                placeholder="状态"
                allowClear
                style={{ width: 112 }}
                onChange={(value) => {
                  setStatus((value as TicketStatus) ?? '');
                  resetPaging();
                }}
                options={STATUS_OPTIONS.map((value) => ({ value, label: ticketStatusLabel(value) }))}
              />
              <Select
                size="small"
                value={priority || undefined}
                placeholder="优先级"
                allowClear
                style={{ width: 100 }}
                onChange={(value) => {
                  setPriority((value as TicketPriority) ?? '');
                  resetPaging();
                }}
                options={PRIORITY_OPTIONS.map((value) => ({ value, label: value }))}
              />
              <Select
                size="small"
                value={type || undefined}
                placeholder="类型"
                allowClear
                style={{ width: 100 }}
                onChange={(value) => {
                  setType((value as TicketType) ?? '');
                  resetPaging();
                }}
                options={TYPE_OPTIONS.map((value) => ({ value, label: ticketTypeLabel(value) }))}
              />
              <Select
                size="small"
                value={source || undefined}
                placeholder="来源"
                allowClear
                style={{ width: 116 }}
                onChange={(value) => {
                  setSource((value as TicketSource) ?? '');
                  resetPaging();
                }}
                options={SOURCE_OPTIONS.map((value) => ({ value, label: ticketSourceLabel(value) }))}
              />
              <Select
                size="small"
                value={sort}
                style={{ width: 132 }}
                onChange={(value) => {
                  setSort(value);
                  resetPaging();
                }}
                options={[
                  { value: 'sla', label: '排序：SLA 升序' },
                  { value: 'updated', label: '排序：最近更新' },
                ]}
              />
            </Space>
          }
          styles={{ body: { padding: 0 } }}
        >
          {ticketsQuery.isError ? (
            <div style={{ padding: 16 }}>
              <ErrorState error={ticketsQuery.error} onRetry={() => void ticketsQuery.refetch()} />
            </div>
          ) : (
            <Table<TicketView>
              rowKey="id"
              columns={columns}
              dataSource={items}
              loading={ticketsQuery.isLoading || ticketsQuery.isFetching}
              pagination={false}
              scroll={{ x: 1120 }}
              onRow={(ticket) => ({
                className: 'clickable-row',
                onClick: () => navigate(`/service/tickets/${ticket.id}`),
              })}
              locale={{
                emptyText: (
                  <EmptyState
                    title={staff ? '当前队列暂无工单' : '你还没有提交过工单'}
                    description={
                      staff
                        ? '可以切换队列或调整筛选条件；工单只会来自真实问答转人工或手工建单。'
                        : '在问答页遇到未解决的问题时，点击「转人工」即可创建工单并携带会话与引用。'
                    }
                    endpoint="GET /api/v1/tickets"
                    action={
                      <Button type="primary" onClick={() => navigate('/ask')}>
                        去问答转人工
                      </Button>
                    }
                  />
                ),
              }}
            />
          )}
          <div className="table-foot">
            <span>
              已选 0 项 · 共 {total} 张工单
              {admin ? ' · 管理员可跨人指派' : staff ? ' · 坐席可领取给自己' : ''}
            </span>
            <Space size={6}>
              <Button
                size="small"
                disabled={tokens.length <= 1}
                onClick={() => setTokens((current) => current.slice(0, -1))}
              >
                上一页
              </Button>
              <Tag>{tokens.length} / {ticketsQuery.data?.nextPageToken ? `${tokens.length + 1}+` : tokens.length}</Tag>
              <Button
                size="small"
                disabled={!ticketsQuery.data?.nextPageToken}
                onClick={() => {
                  const next = ticketsQuery.data?.nextPageToken;
                  if (next) {
                    setTokens((current) => [...current, next]);
                  }
                }}
              >
                下一页
              </Button>
            </Space>
          </div>
        </Card>
      </div>
    </div>
  );
}
