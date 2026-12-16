import type { ReactNode } from 'react';
import { useMemo, useState } from 'react';
import { ArrowLeftOutlined, ReloadOutlined, SendOutlined, UserSwitchOutlined } from '@ant-design/icons';
import {
  Alert,
  App,
  Button,
  Card,
  Empty,
  Input,
  Modal,
  Select,
  Space,
  Spin,
  Tag,
} from 'antd';
import { useNavigate, useParams } from 'react-router-dom';
import { PageHeader } from '@/components/PageHeader';
import { ErrorState } from '@/components/StateBlocks';
import {
  useAddTicketComment,
  useAssignTicket,
  useMe,
  useTicket,
  useTicketAssignees,
  useTransitionTicket,
} from '@/api/queries';
import type { TicketEventView, TicketStatus, TicketView, TransitionTicketRequest } from '@/api/types';
import {
  TICKET_PRIORITY_COLORS,
  TICKET_STATUS_COLORS,
  ticketEventLabel,
  ticketSourceLabel,
  ticketStatusLabel,
  ticketTypeLabel,
} from '@/lib/labels';
import { formatDateTime, formatRelative } from '@/lib/format';

const STAFF_ROLES = new Set(['operator', 'service_agent', 'tenant_admin', 'tenant_owner']);
const ADMIN_ROLES = new Set(['tenant_admin', 'tenant_owner']);

function Panel({ title, extra, children }: { title: string; extra?: ReactNode; children: ReactNode }) {
  return (
    <section className="panel">
      <header className="panel-hd">
        <h4>{title}</h4>
        {extra ? <div className="panel-extra">{extra}</div> : null}
      </header>
      <div className="panel-bd">{children}</div>
    </section>
  );
}

function MiniEmpty({ title, desc }: { title: string; desc: string }) {
  return (
    <div className="mini-empty">
      <div className="mini-empty-title">{title}</div>
      <div className="mini-empty-desc">{desc}</div>
    </div>
  );
}

function slaText(ticket: TicketView): string {
  if (ticket.resolveRemainingSeconds === null) {
    return ticket.resolvedAt ? `已解决 ${formatRelative(ticket.resolvedAt)}` : '—';
  }
  const seconds = ticket.resolveRemainingSeconds;
  const abs = Math.abs(seconds);
  const days = Math.floor(abs / 86400);
  const hours = Math.floor((abs % 86400) / 3600);
  const minutes = Math.floor((abs % 3600) / 60);
  const text = days > 0 ? `${days}天${hours}时` : hours > 0 ? `${hours}时${minutes}分` : `${minutes}分`;
  return seconds < 0 ? `已超时 ${text}` : `剩余 ${text}`;
}

const TRANSITION_LABELS: Record<string, string> = {
  in_progress: '开始处理',
  pending_confirm: '标记待确认',
  resolved: '标记解决',
  closed: '关闭工单',
  transferred: '转出',
  pending: '退回队列',
};

function eventNote(event: TicketEventView): string {
  const note = event.detail?.note;
  return typeof note === 'string' && note ? note : '';
}

export function TicketDetailPage() {
  const { id } = useParams();
  const navigate = useNavigate();
  const { message: toast } = App.useApp();
  const me = useMe();
  const staff = Boolean(me.data?.roles.some((role) => STAFF_ROLES.has(role)));
  const admin = Boolean(me.data?.roles.some((role) => ADMIN_ROLES.has(role)));

  const ticketQuery = useTicket(id);
  const assigneesQuery = useTicketAssignees(staff);
  const assignTicket = useAssignTicket();
  const transitionTicket = useTransitionTicket();
  const addComment = useAddTicketComment();

  const [assignOpen, setAssignOpen] = useState(false);
  const [assigneeId, setAssigneeId] = useState<string>();
  const [transition, setTransition] = useState<TicketStatus | null>(null);
  const [note, setNote] = useState('');
  const [comment, setComment] = useState('');
  const [visibility, setVisibility] = useState<'public' | 'internal'>('public');

  const detail = ticketQuery.data;
  const ticket = detail?.ticket;
  const isRequester = Boolean(ticket && me.data?.userId === ticket.requesterId);

  const assignOptions = useMemo(() => {
    const members = assigneesQuery.data ?? [];
    const filtered = admin ? members : members.filter((member) => member.id === me.data?.userId);
    return filtered.map((member) => ({
      value: member.id,
      label: member.displayName + (member.email ? ` · ${member.email}` : ''),
    }));
  }, [admin, assigneesQuery.data, me.data?.userId]);

  const canComment = Boolean(ticket) && (staff || (isRequester && ticket?.status !== 'closed'));
  const commentVisibilityLocked = !staff || ticket?.status === 'closed';

  const submitAssign = async () => {
    if (!ticket || !assigneeId) {
      return;
    }
    try {
      await assignTicket.mutateAsync({ ticketId: ticket.id, request: { assigneeId } });
      setAssignOpen(false);
      setAssigneeId(undefined);
      toast.success('已更新处理人');
    } catch (error) {
      toast.error(`指派失败：${(error as { detail?: string }).detail ?? '请稍后重试'}`);
    }
  };

  const submitTransition = async () => {
    if (!ticket || !transition) {
      return;
    }
    const request: TransitionTicketRequest = { status: transition, note: note.trim() || undefined };
    try {
      await transitionTicket.mutateAsync({ ticketId: ticket.id, request });
      toast.success(`已${TRANSITION_LABELS[transition] ?? '更新状态'}`);
      setTransition(null);
      setNote('');
    } catch (error) {
      toast.error(`状态变更失败：${(error as { detail?: string }).detail ?? '请稍后重试'}`);
    }
  };

  const submitComment = async () => {
    if (!ticket || !comment.trim()) {
      return;
    }
    try {
      const effectiveVisibility =
        staff && ticket.status === 'closed'
          ? 'internal'
          : commentVisibilityLocked
            ? 'public'
            : visibility;
      await addComment.mutateAsync({
        ticketId: ticket.id,
        request: { body: comment.trim(), visibility: effectiveVisibility },
      });
      setComment('');
      toast.success('评论已发送');
    } catch (error) {
      toast.error(`评论失败：${(error as { detail?: string }).detail ?? '请稍后重试'}`);
    }
  };

  const renderActions = () => {
    if (!ticket) {
      return null;
    }
    const actions: ReactNode[] = [];
    const assignable = ['pending', 'in_progress', 'pending_approval', 'pending_confirm'].includes(
      ticket.status,
    );
    if (staff) {
      if (assignable) {
        actions.push(
          <Button key="assign" size="small" icon={<UserSwitchOutlined />} onClick={() => setAssignOpen(true)}>
            指派
          </Button>,
        );
      }
      if (ticket.status === 'pending') {
        actions.push(
          <Button key="start" size="small" type="primary" onClick={() => setTransition('in_progress')}>
            开始处理
          </Button>,
        );
      }
      if (ticket.status === 'in_progress') {
        actions.push(
          <Button key="confirm" size="small" onClick={() => setTransition('pending_confirm')}>
            待确认
          </Button>,
        );
        actions.push(
          <Button key="resolve" size="small" type="primary" onClick={() => setTransition('resolved')}>
            标记解决
          </Button>,
        );
      }
      if (ticket.status === 'pending_confirm') {
        actions.push(
          <Button key="resolve2" size="small" type="primary" onClick={() => setTransition('resolved')}>
            标记解决
          </Button>,
        );
      }
      if (ticket.status === 'resolved') {
        actions.push(
          <Button key="close" size="small" type="primary" onClick={() => setTransition('closed')}>
            关闭工单
          </Button>,
        );
      }
      if (ticket.status === 'resolved' || ticket.status === 'closed') {
        actions.push(
          <Button key="reopen" size="small" onClick={() => setTransition('in_progress')}>
            重开
          </Button>,
        );
      }
    } else if (isRequester) {
      if (ticket.status === 'pending_confirm') {
        actions.push(
          <Button key="accept" size="small" type="primary" onClick={() => setTransition('resolved')}>
            确认解决
          </Button>,
        );
        actions.push(
          <Button key="reject" size="small" onClick={() => setTransition('in_progress')}>
            未解决
          </Button>,
        );
      }
      if (ticket.status === 'resolved') {
        actions.push(
          <Button key="close" size="small" type="primary" onClick={() => setTransition('closed')}>
            确认并关闭
          </Button>,
        );
        actions.push(
          <Button key="reopen2" size="small" onClick={() => setTransition('in_progress')}>
            重开
          </Button>,
        );
      }
      if (ticket.status === 'closed') {
        actions.push(
          <Button key="reopen3" size="small" onClick={() => setTransition('in_progress')}>
            重开（7 日内）
          </Button>,
        );
      }
    }
    return actions;
  };

  if (ticketQuery.isLoading) {
    return (
      <div className="panel-loading">
        <Spin />
      </div>
    );
  }

  if (ticketQuery.isError || !detail || !ticket) {
    return (
      <div>
        <PageHeader
          title="工单详情"
          actions={
            <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/service/tickets')}>
              返回工作台
            </Button>
          }
        />
        <ErrorState error={ticketQuery.error} onRetry={() => void ticketQuery.refetch()} />
      </div>
    );
  }

  return (
    <div>
      <PageHeader
        title="工单详情"
        description="左侧看来源会话与 SLA，中间处理评论与状态，右侧保留 AI 辅助位（未接入 AI 摘要，不展示模拟结论）。"
        actions={
          <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/service/tickets')}>
            返回工作台
          </Button>
        }
      />

      {!staff && !isRequester ? (
        <Alert
          className="state-alert"
          type="warning"
          showIcon
          message="无权查看该工单"
          description="普通用户只能查看自己提交的工单。"
        />
      ) : null}

      <Card className="surface-card ticket-head-card mt16" styles={{ body: { padding: 0 } }}>
        <div className="ticket-head">
          <span className="ticket-id">{ticket.ticketNo}</span>
          <h2>{ticket.title}</h2>
          <Tag color={TICKET_STATUS_COLORS[ticket.status]}>{ticketStatusLabel(ticket.status)}</Tag>
          <Tag color={TICKET_PRIORITY_COLORS[ticket.priority]}>{ticket.priority}</Tag>
          {ticket.reopenCount > 0 ? <Tag color="orange">重开 {ticket.reopenCount} 次</Tag> : null}
          <div className="ticket-head-actions">
            <Button
              size="small"
              icon={<ReloadOutlined />}
              onClick={() => void ticketQuery.refetch()}
              loading={ticketQuery.isFetching}
            >
              刷新
            </Button>
            {renderActions()}
          </div>
        </div>
        <div className="ticket-meta">
          <span>
            提交人 <b>{ticket.requesterName}</b>
          </span>
          <span>
            来源 <b>{ticketSourceLabel(ticket.source)}</b>
          </span>
          <span>
            处理人 <b>{ticket.assigneeName ?? '未指派'}</b>
          </span>
          <span>
            类型 <b>{ticketTypeLabel(ticket.type)}</b>
          </span>
          <span>
            创建时间 <b>{formatDateTime(ticket.createdAt)}</b>
          </span>
          <span style={{ color: ticket.resolveBreached ? 'var(--red)' : undefined }}>
            SLA 解决 <b>{slaText(ticket)}</b>
          </span>
          <span>
            首次响应 <b>{ticket.firstRespondedAt ? formatDateTime(ticket.firstRespondedAt) : '未响应'}</b>
          </span>
        </div>
      </Card>

      <div className="ticket-grid mt16">
        <div className="ticket-col">
          <Panel title="来源会话" extra={<Tag color="blue">{ticketSourceLabel(ticket.source)}</Tag>}>
            {detail.sessionContext?.question ? (
              <div>
                <div className="mini-empty-title">用户问题</div>
                <div className="bubble" style={{ marginBottom: 10 }}>
                  {detail.sessionContext.question}
                </div>
                {detail.sessionContext.answer ? (
                  <>
                    <div className="mini-empty-title">当轮答案</div>
                    <div className="mini-empty-desc" style={{ marginBottom: 10 }}>
                      {detail.sessionContext.answer}
                    </div>
                  </>
                ) : null}
                {(detail.sessionContext.citations ?? []).length > 0 ? (
                  <div>
                    <div className="mini-empty-title">引用</div>
                    {(detail.sessionContext.citations ?? []).map((citation) => (
                      <div key={citation.chunkId} className="citation">
                        <span className="citation-index">[{citation.index}]</span>
                        <div className="citation-body">
                          <b>{citation.documentTitle}</b>
                          <div className="citation-snippet">{citation.snippet}</div>
                        </div>
                      </div>
                    ))}
                  </div>
                ) : (
                  <div className="mini-empty-desc">当轮回答没有引用。</div>
                )}
              </div>
            ) : (
              <MiniEmpty title="没有来源会话" desc="手工创建的工单不携带问答上下文。" />
            )}
          </Panel>

          <Panel title="工单字段">
            <div className="mini-empty">
              <div className="mini-empty-desc">
                提交人：{ticket.requesterName}
                <br />
                处理人：{ticket.assigneeName ?? '未指派'}
                <br />
                处理组：{ticket.groupName ?? '未设置'}
                <br />
                联系方式：{ticket.contact ?? '未填写'}
                <br />
                首次响应时限：{formatDateTime(ticket.firstResponseDueAt)}
                <br />
                解决时限：{formatDateTime(ticket.resolveDueAt)}
                <br />
                标签：{ticket.tags.length > 0 ? ticket.tags.join('、') : '无'}
              </div>
            </div>
          </Panel>

          <Panel title="知识缺口" extra={<Tag>{ticket.knowledgeGap ? '已标记' : '未标记'}</Tag>}>
            <MiniEmpty title="P1 不自动判定" desc="知识缺口标记与知识草稿反哺在下一阶段接入，当前不伪造判定结果。" />
          </Panel>
        </div>

        <Card
          className="surface-card"
          title="处理记录"
          extra={
            <Tag>
              {detail.comments.length} 条评论 · {detail.events.length} 条系统事件
            </Tag>
          }
          styles={{ body: { padding: 0 } }}
        >
          <div className="ticket-thread">
            {detail.comments.length === 0 && detail.events.length === 0 ? (
              <Empty
                image={Empty.PRESENTED_IMAGE_SIMPLE}
                description={
                  <div className="empty-copy">
                    <div className="empty-title">暂无处理记录</div>
                    <div className="empty-desc">系统事件与评论会实时写入工单事件表，不使用前端模拟数据。</div>
                  </div>
                }
              />
            ) : (
              <Space direction="vertical" size={16} style={{ width: '100%' }}>
                {detail.events.map((event) => (
                  <div key={event.id} className="timeline-empty" style={{ alignItems: 'flex-start' }}>
                    <span className="dot" style={{ marginTop: 6 }} />
                    <div>
                      <div>
                        <b>{ticketEventLabel(event.type)}</b>
                        {event.fromStatus || event.toStatus ? (
                          <span className="muted">
                            {' '}
                            {event.fromStatus ? ticketStatusLabel(event.fromStatus) : '—'} →{' '}
                            {event.toStatus ? ticketStatusLabel(event.toStatus) : '—'}
                          </span>
                        ) : null}
                      </div>
                      <div className="mini-empty-desc">
                        {event.actorName ?? '系统'} · {formatDateTime(event.createdAt)}
                        {eventNote(event) ? ` · ${eventNote(event)}` : ''}
                      </div>
                    </div>
                  </div>
                ))}
                {detail.comments.map((item) => (
                  <div
                    key={item.id}
                    className={`msg ${item.visibility === 'internal' ? 'ai' : 'user'}`}
                    style={{ marginTop: 0 }}
                  >
                    <div className="who">{item.visibility === 'internal' ? '内' : '评'}</div>
                    <div className="body">
                      <div className="name">
                        {item.authorName}
                        {item.visibility === 'internal' ? <Tag color="orange">内部备注</Tag> : <Tag>公开</Tag>}
                        <span className="muted">{formatDateTime(item.createdAt)}</span>
                      </div>
                      <div className="bubble">{item.body}</div>
                    </div>
                  </div>
                ))}
              </Space>
            )}
          </div>
          <div className="composer">
            {canComment ? (
              <div className="composer-box">
                <Input.TextArea
                  value={comment}
                  onChange={(event) => setComment(event.target.value)}
                  autoSize={{ minRows: 3, maxRows: 6 }}
                  variant="borderless"
                  maxLength={5000}
                  placeholder={
                    commentVisibilityLocked
                      ? '工单已关闭，只能添加内部备注'
                      : staff
                        ? '回复提交人，或切换到内部备注'
                        : '补充说明你的问题（公开给坐席）'
                  }
                />
                <div className="composer-row">
                  {staff ? (
                    <Select
                      size="small"
                      value={visibility}
                      onChange={setVisibility}
                      style={{ width: 120 }}
                      disabled={ticket.status === 'closed'}
                      options={[
                        { value: 'public', label: '公开回复' },
                        { value: 'internal', label: '内部备注' },
                      ]}
                    />
                  ) : (
                    <Tag>公开评论</Tag>
                  )}
                  <span className="hint">
                    {ticket.status === 'closed' ? '已关闭工单不可编辑内容，仅可加内部备注' : '评论写入工单事件与审计'}
                  </span>
                  <Button
                    size="small"
                    type="primary"
                    icon={<SendOutlined />}
                    loading={addComment.isPending}
                    disabled={!comment.trim()}
                    onClick={() => void submitComment()}
                  >
                    发送
                  </Button>
                </div>
              </div>
            ) : (
              <Alert
                type="info"
                showIcon
                message="当前不可评论"
                description={
                  ticket.status === 'closed'
                    ? '工单已关闭；如需继续处理，请先重开。'
                    : '只有提交人、坐席或管理员可以评论该工单。'
                }
              />
            )}
          </div>
        </Card>

        <div className="ticket-col">
          <Panel title="AI 摘要" extra={<Tag>未接入</Tag>}>
            <MiniEmpty title="暂无 AI 摘要" desc="P1 不生成 AI 摘要，详情页保留字段位，不展示模拟现象/诉求。" />
          </Panel>
          <Panel title="建议回复" extra={<Tag>未接入</Tag>}>
            <MiniEmpty title="暂无建议回复" desc="建议回复需检索与模型链路支持，未接入前不提供假文本。" />
          </Panel>
          <Panel title="操作时间线">
            {detail.events.length === 0 ? (
              <div className="timeline-empty">
                <span className="dot" />
                <span>暂无操作</span>
              </div>
            ) : (
              <div className="mini-empty-desc">
                {detail.events.slice(-6).map((event) => (
                  <div key={event.id}>
                    {formatDateTime(event.createdAt)} · {ticketEventLabel(event.type)} ·{' '}
                    {event.actorName ?? '系统'}
                  </div>
                ))}
              </div>
            )}
          </Panel>
          <Panel title="权限说明">
            <div className="mini-empty-desc">
              当前身份：{staff ? (admin ? '管理员' : '坐席') : '普通用户'}
              <br />
              普通用户：查看/评论自己的工单，确认解决或重开。
              <br />
              坐席：查看全部、领取/指派给自己、状态流转、内部备注。
              <br />
              管理员：可跨人指派与退回队列。
            </div>
          </Panel>
        </div>
      </div>

      <Modal
        title="指派工单"
        open={assignOpen}
        onCancel={() => setAssignOpen(false)}
        onOk={() => void submitAssign()}
        okText="确认指派"
        cancelText="取消"
        confirmLoading={assignTicket.isPending}
        okButtonProps={{ disabled: !assigneeId }}
      >
        <Space direction="vertical" size={12} style={{ width: '100%' }}>
          {assigneesQuery.isError ? (
            <Alert
              type="warning"
              showIcon
              message="成员目录不可用"
              description="无法读取租户成员，暂时只能领取给自己。请确认 forge-api 已启动。"
            />
          ) : null}
          <Select
            style={{ width: '100%' }}
            placeholder="选择处理人"
            value={assigneeId}
            onChange={setAssigneeId}
            loading={assigneesQuery.isLoading}
            options={assignOptions}
            notFoundContent={<Empty description="没有可选成员" image={Empty.PRESENTED_IMAGE_SIMPLE} />}
          />
          {!admin ? (
            <span className="muted">坐席只能指派给自己；跨人指派需要租户管理员。</span>
          ) : null}
        </Space>
      </Modal>

      <Modal
        title={transition ? `确认${TRANSITION_LABELS[transition] ?? '变更状态'}` : '变更状态'}
        open={transition !== null}
        onCancel={() => {
          setTransition(null);
          setNote('');
        }}
        onOk={() => void submitTransition()}
        okText="确认"
        cancelText="取消"
        confirmLoading={transitionTicket.isPending}
      >
        <Space direction="vertical" size={10} style={{ width: '100%' }}>
          <div className="mini-empty-desc">
            当前状态：{ticketStatusLabel(ticket.status)}，目标状态：
            {transition ? ticketStatusLabel(transition) : '—'}。状态变更会写审计与工单事件。
          </div>
          <Input.TextArea
            value={note}
            onChange={(event) => setNote(event.target.value)}
            autoSize={{ minRows: 3, maxRows: 5 }}
            maxLength={1000}
            placeholder="流转说明（可选，例如：已电话确认、重复工单等）"
          />
        </Space>
      </Modal>
    </div>
  );
}
