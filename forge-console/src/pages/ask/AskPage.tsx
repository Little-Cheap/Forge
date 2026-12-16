import { useEffect, useMemo, useRef, useState } from 'react';
import {
  BulbOutlined,
  CopyOutlined,
  CustomerServiceOutlined,
  DeleteOutlined,
  DislikeOutlined,
  FileTextOutlined,
  LikeOutlined,
  PlusOutlined,
  SendOutlined,
} from '@ant-design/icons';
import { Alert, App, Button, Card, Drawer, Empty, Input, Modal, Popconfirm, Popover, Select, Space, Spin, Tag, Tooltip } from 'antd';
import { useQueryClient } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import { apiStream, describeApiError, type SseEvent } from '@/api/client';
import {
  useCreateSession,
  useCreateTicket,
  useDeleteSession,
  useGatewayStatus,
  useSendFeedback,
  useSessionMessages,
  useSessions,
} from '@/api/queries';
import type {
  AskMessageView,
  CitationView,
  FeedbackRating,
  FeedbackReason,
  TicketType,
  TicketView,
} from '@/api/types';
import { ticketTypeLabel } from '@/lib/labels';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState } from '@/components/StateBlocks';
import { formatRelative } from '@/lib/format';

const EXAMPLES = [
  '试用期年假怎么算？',
  '报销单据需要哪些材料？',
  '客户要开专票怎么走流程？',
  '远程办公申请条件是什么？',
  '设备借用与归还时限？',
];

const REASONS: Array<{ value: FeedbackReason; label: string }> = [
  { value: 'inaccurate', label: '不准确' },
  { value: 'incomplete', label: '不完整' },
  { value: 'outdated', label: '过时' },
  { value: 'irrelevant', label: '不相关' },
];

const CONFIDENCE_LABEL: Record<string, string> = {
  high: '高置信',
  medium: '中置信',
  low: '低置信',
};

const TICKET_TYPES: TicketType[] = ['consult', 'incident', 'complaint', 'request', 'other'];

interface StreamingAnswer {
  question: string;
  answer: string;
  citations: CitationView[];
  confidence?: string;
  messageId?: string;
  error?: string;
  status: 'streaming' | 'done' | 'error';
}

interface StreamPayload {
  delta?: string;
  text?: string;
  citations?: CitationView[];
  confidence?: string;
  messageId?: string;
  message?: string;
  code?: string;
}

function reasonLabel(reason: string | null): string {
  return REASONS.find((item) => item.value === reason)?.label ?? '未选择原因';
}

function FeedbackControl({ message }: { message: AskMessageView }) {
  const { message: toast } = App.useApp();
  const mutation = useSendFeedback();
  const [open, setOpen] = useState(false);

  const submit = (rating: FeedbackRating, reason?: FeedbackReason) => {
    mutation.mutate(
      { messageId: message.id, rating, reason },
      {
        onSuccess: () => {
          setOpen(false);
          toast.success('反馈已记录');
        },
        onError: (error) => {
          toast.error(`反馈提交失败：${describeApiError(error).detail}`);
        },
      },
    );
  };

  if (message.feedback) {
    return (
      <Tag color={message.feedback === 'positive' ? 'green' : 'orange'} bordered={false}>
        已反馈 · {message.feedback === 'positive' ? '有帮助' : reasonLabel(message.feedbackReason)}
      </Tag>
    );
  }

  return (
    <Space size={2}>
      <Tooltip title="有帮助">
        <Button
          size="small"
          type="text"
          icon={<LikeOutlined />}
          loading={mutation.isPending}
          onClick={() => submit('positive')}
        />
      </Tooltip>
      <Popover
        open={open}
        onOpenChange={setOpen}
        trigger="click"
        title="哪里不满意？"
        content={
          <Space direction="vertical" size={2}>
            {REASONS.map((reason) => (
              <Button key={reason.value} size="small" type="text" onClick={() => submit('negative', reason.value)}>
                {reason.label}
              </Button>
            ))}
          </Space>
        }
      >
        <Button size="small" type="text" icon={<DislikeOutlined />} />
      </Popover>
    </Space>
  );
}

function CitationList({ citations, onOpenAll }: { citations: CitationView[]; onOpenAll: () => void }) {
  if (citations.length === 0) {
    return null;
  }
  return (
    <div className="citation-list">
      {citations.slice(0, 3).map((citation) => (
        <div className="citation" key={citation.chunkId}>
          <span className="citation-index">[{citation.index}]</span>
          <div className="citation-body">
            <b>{citation.documentTitle}</b>
            <div className="citation-snippet">{citation.snippet}</div>
            <div className="citation-meta">
              {citation.kbName} · 相似度 {citation.score.toFixed(2)} · 第 {citation.seq + 1} 块
            </div>
          </div>
        </div>
      ))}
      {citations.length > 3 ? (
        <Button type="link" size="small" onClick={onOpenAll}>
          查看全部 {citations.length} 条引用
        </Button>
      ) : null}
    </div>
  );
}

function UserBubble({ content, at }: { content: string; at: string }) {
  return (
    <div className="msg user">
      <div className="who">我</div>
      <div className="body">
        <div className="name">
          你 · Web <span className="muted">{at}</span>
        </div>
        <div className="bubble">{content}</div>
      </div>
    </div>
  );
}

export function AskPage() {
  const { message: toast } = App.useApp();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const sessionsQuery = useSessions();
  const gatewayQuery = useGatewayStatus();
  const createSession = useCreateSession();
  const deleteSession = useDeleteSession();
  const createTicket = useCreateTicket();

  const [selectedId, setSelectedId] = useState<string>();
  const [draft, setDraft] = useState('');
  const [pendingQuestion, setPendingQuestion] = useState<string | null>(null);
  const [streaming, setStreaming] = useState<StreamingAnswer | null>(null);
  const [refsOpen, setRefsOpen] = useState(false);
  const [handoffOpen, setHandoffOpen] = useState(false);
  const [handoffType, setHandoffType] = useState<TicketType>('consult');
  const [handoffNote, setHandoffNote] = useState('');
  const [receipt, setReceipt] = useState<TicketView | null>(null);
  const chatEndRef = useRef<HTMLDivElement>(null);

  const messagesQuery = useSessionMessages(selectedId);
  const sessions = useMemo(() => sessionsQuery.data?.items ?? [], [sessionsQuery.data]);
  const messages = useMemo(() => messagesQuery.data ?? [], [messagesQuery.data]);

  useEffect(() => {
    if (streaming?.messageId && messages.some((item) => item.id === streaming.messageId)) {
      setStreaming(null);
    }
  }, [messages, streaming]);

  useEffect(() => {
    chatEndRef.current?.scrollIntoView({ behavior: 'smooth', block: 'end' });
  }, [messages, streaming?.answer, pendingQuestion]);

  const latestCitations = useMemo(() => {
    if (streaming && streaming.citations.length > 0) {
      return streaming.citations;
    }
    for (let i = messages.length - 1; i >= 0; i -= 1) {
      if (messages[i].citations.length > 0) {
        return messages[i].citations;
      }
    }
    return [];
  }, [messages, streaming]);

  const busy = streaming?.status === 'streaming' || pendingQuestion !== null;

  const handleStreamEvent = (event: SseEvent) => {
    let payload: StreamPayload;
    try {
      payload = JSON.parse(event.data) as StreamPayload;
    } catch {
      return;
    }
    if (event.event === 'text.delta' && payload.delta) {
      setStreaming((current) => (current ? { ...current, answer: current.answer + payload.delta } : current));
    } else if (event.event === 'retrieval.completed') {
      setStreaming((current) => (current ? { ...current, citations: payload.citations ?? [] } : current));
    } else if (event.event === 'text.done') {
      setStreaming((current) =>
        current
          ? {
              ...current,
              answer: payload.text ?? current.answer,
              citations: payload.citations ?? current.citations,
              confidence: payload.confidence,
              messageId: payload.messageId,
              status: 'done',
            }
          : current,
      );
    } else if (event.event === 'run.failed') {
      setStreaming((current) =>
        current
          ? { ...current, status: 'error', error: payload.message ?? '回答生成失败' }
          : current,
      );
    }
  };

  const send = async () => {
    const text = draft.trim();
    if (!text || busy) {
      return;
    }
    setDraft('');
    setPendingQuestion(text);
    let sessionId = selectedId;
    try {
      if (!sessionId) {
        const created = await createSession.mutateAsync({});
        sessionId = created.id;
        setSelectedId(created.id);
      }
      setStreaming({ question: text, answer: '', citations: [], status: 'streaming' });
      await apiStream(`/api/v1/sessions/${sessionId}/messages`, { content: text }, handleStreamEvent);
      await queryClient.invalidateQueries({ queryKey: ['sessions', sessionId, 'messages'] });
      await queryClient.invalidateQueries({ queryKey: ['sessions'] });
    } catch (error) {
      const detail = describeApiError(error);
      setStreaming((current) =>
        current
          ? { ...current, status: 'error', error: detail.detail }
          : { question: text, answer: '', citations: [], status: 'error', error: detail.detail },
      );
      await queryClient.invalidateQueries({ queryKey: ['sessions', sessionId, 'messages'] });
      await queryClient.invalidateQueries({ queryKey: ['sessions'] });
    } finally {
      setPendingQuestion(null);
    }
  };

  const startNewSession = () => {
    if (busy) {
      toast.warning('回答生成中，请稍后再切换会话');
      return;
    }
    setSelectedId(undefined);
    setStreaming(null);
    setPendingQuestion(null);
    setDraft('');
  };

  const selectSession = (sessionId: string) => {
    if (busy && sessionId !== selectedId) {
      toast.warning('回答生成中，请稍后再切换会话');
      return;
    }
    setSelectedId(sessionId);
    setStreaming(null);
  };

  const removeSession = async (sessionId: string) => {
    try {
      await deleteSession.mutateAsync(sessionId);
      if (selectedId === sessionId) {
        setSelectedId(undefined);
        setStreaming(null);
      }
      toast.success('会话已删除');
    } catch (error) {
      toast.error(`删除失败：${describeApiError(error).detail}`);
    }
  };

  const copyAnswer = async (text: string) => {
    try {
      await navigator.clipboard.writeText(text);
      toast.success('已复制答案');
    } catch {
      toast.warning('浏览器未授权剪贴板，请手动复制');
    }
  };

  const lastQuestion = useMemo(() => {
    for (let i = messages.length - 1; i >= 0; i -= 1) {
      if (messages[i].role === 'user') {
        return messages[i].content;
      }
    }
    return '';
  }, [messages]);

  const handoffReady = Boolean(selectedId) && messages.length > 0 && !busy;

  const openHandoff = () => {
    if (!handoffReady) {
      toast.warning('先提一个问题并收到回答，再转人工');
      return;
    }
    setHandoffOpen(true);
  };

  const submitHandoff = async () => {
    if (!selectedId) {
      return;
    }
    try {
      const ticket = await createTicket.mutateAsync({
        sessionId: selectedId,
        type: handoffType,
        description: handoffNote.trim() || undefined,
      });
      setReceipt(ticket);
      setHandoffOpen(false);
      setHandoffNote('');
      toast.success(`已创建工单 ${ticket.ticketNo}`);
    } catch (error) {
      toast.error(`转人工失败：${describeApiError(error).detail}`);
    }
  };

  const gateway = gatewayQuery.data;
  const mockMode = gateway?.mock ?? false;

  return (
    <div>
      <PageHeader
        title="问答"
        description="答案只基于你有权限访问的知识库生成，先检索再作答；没有可靠依据时会明确说明，不会编造。"
        actions={
          <Space wrap>
            {gateway ? (
              <Tooltip title={gateway.note}>
                <Tag color={mockMode ? 'orange' : 'green'} bordered={false}>
                  {mockMode ? 'Mock 模型' : '真实模型'} · {gateway.provider}
                </Tag>
              </Tooltip>
            ) : null}
            <Button type="primary" icon={<PlusOutlined />} onClick={startNewSession}>
              新会话
            </Button>
          </Space>
        }
      />

      {mockMode ? (
        <Alert
          className="state-alert"
          type="warning"
          showIcon
          message="当前使用本地 Mock 模型（未配置模型密钥）"
          description={
            <span>
              检索、引用与持久化链路真实可用；答案文本由 Mock Provider 生成，仅用于验证闭环。
              配置 <code>OPENAI_API_KEY</code> 后切换为 OpenAI 兼容 Provider。
            </span>
          }
        />
      ) : null}

      {receipt ? (
        <Alert
          className="state-alert"
          type="success"
          showIcon
          closable
          onClose={() => setReceipt(null)}
          message={`工单已创建：${receipt.ticketNo}`}
          description={
            <Space wrap>
              <span>
                {ticketTypeLabel(receipt.type)} · {receipt.priority} · 状态{' '}
                {receipt.assigneeName ? `已指派给 ${receipt.assigneeName}` : '已进入待处理队列'}
              </span>
              <Button size="small" type="link" onClick={() => navigate(`/service/tickets/${receipt.id}`)}>
                查看工单详情
              </Button>
            </Space>
          }
        />
      ) : null}

      <div className="ask-layout">
        <Card className="surface-card" title="最近会话" styles={{ body: { padding: 8 } }}>
          {sessionsQuery.isLoading ? (
            <div className="panel-loading">
              <Spin size="small" />
            </div>
          ) : sessionsQuery.isError ? (
            <ErrorState error={sessionsQuery.error} onRetry={() => void sessionsQuery.refetch()} compact />
          ) : sessions.length === 0 ? (
            <EmptyState
              title="还没有会话"
              description="发送第一个问题后会自动创建会话；历史会话与反馈都会持久化。"
              endpoint="GET /api/v1/sessions"
            />
          ) : (
            <div className="session-list">
              {sessions.map((session) => (
                <div
                  key={session.id}
                  role="button"
                  tabIndex={0}
                  className={`session-item${session.id === selectedId ? ' is-active' : ''}`}
                  onClick={() => selectSession(session.id)}
                  onKeyDown={(event) => {
                    if (event.key === 'Enter' || event.key === ' ') {
                      selectSession(session.id);
                    }
                  }}
                >
                  <div className="session-main">
                    <div className="session-title">{session.title}</div>
                    <div className="session-meta">
                      {formatRelative(session.lastActiveAt)} · {session.messageCount} 条消息
                      {session.ticketId ? <Tag color="blue" bordered={false}>已转工单</Tag> : null}
                    </div>
                  </div>
                  <Popconfirm
                    title="删除该会话？"
                    description="会话与消息将从列表隐藏，已生成的审计记录保留。"
                    okText="删除"
                    cancelText="取消"
                    onConfirm={(event) => {
                      event?.stopPropagation();
                      void removeSession(session.id);
                    }}
                    onCancel={(event) => event?.stopPropagation()}
                  >
                    <Button
                      className="session-delete"
                      size="small"
                      type="text"
                      icon={<DeleteOutlined />}
                      onClick={(event) => event.stopPropagation()}
                    />
                  </Popconfirm>
                </div>
              ))}
            </div>
          )}
          <div className="card-foot-note">共 {sessions.length} 个会话 · 会话与消息保留 ≥ 180 天</div>
        </Card>

        <Card
          className="surface-card ask-card"
          title={
            <Space size={8}>
              <span>问答会话</span>
              {messagesQuery.isFetching ? <Tag color="processing">同步中</Tag> : null}
            </Space>
          }
          extra={
            <Space size={8} wrap>
              <Button size="small" icon={<FileTextOutlined />} onClick={() => setRefsOpen(true)}>
                引用（{latestCitations.length}）
              </Button>
              <Tooltip title={handoffReady ? '把当前会话与引用转成工单' : '至少完成一轮问答后可转人工'}>
                <Button
                  size="small"
                  icon={<CustomerServiceOutlined />}
                  disabled={!handoffReady}
                  onClick={openHandoff}
                >
                  转人工
                </Button>
              </Tooltip>
            </Space>
          }
          styles={{ body: { padding: 0 } }}
        >
          <div className="ask-chat">
            {messages.length === 0 && !streaming && !pendingQuestion ? (
              <div className="ask-welcome">
                <div className="ask-hero-mark">F</div>
                <h2>你好，我是 Forge 助手</h2>
                <p>我会先检索你有权限访问的知识，再基于引用回答；没有可靠依据时会明确说不确定。</p>
                <div className="ask-examples-label">
                  <BulbOutlined /> 你可以这样问（点击填入输入框）
                </div>
                <div className="sugg">
                  {EXAMPLES.map((example) => (
                    <button key={example} type="button" onClick={() => setDraft(example)}>
                      {example}
                    </button>
                  ))}
                </div>
              </div>
            ) : null}

            {messages.map((item) =>
              item.role === 'user' ? (
                <UserBubble key={item.id} content={item.content} at={formatRelative(item.createdAt)} />
              ) : (
                <div key={item.id} className="msg ai">
                  <div className="who">F</div>
                  <div className="body">
                    <div className="name">
                      Forge 助手
                      <span className="muted">{formatRelative(item.createdAt)}</span>
                      {item.confidence ? (
                        <Tag color={item.confidence === 'low' ? 'orange' : 'blue'} bordered={false}>
                          {CONFIDENCE_LABEL[item.confidence] ?? item.confidence}
                        </Tag>
                      ) : null}
                      {item.mock ? <Tag bordered={false}>Mock</Tag> : null}
                    </div>
                    <div className="bubble answer-bubble">{item.content}</div>
                    <CitationList citations={item.citations} onOpenAll={() => setRefsOpen(true)} />
                    <div className="msg-actions">
                      <Button size="small" type="text" icon={<CopyOutlined />} onClick={() => void copyAnswer(item.content)}>
                        复制
                      </Button>
                      <FeedbackControl message={item} />
                      {item.latencyMs ? (
                        <span className="muted">{(item.latencyMs / 1000).toFixed(1)}s</span>
                      ) : null}
                    </div>
                  </div>
                </div>
              ),
            )}

            {pendingQuestion ? <UserBubble content={pendingQuestion} at="刚刚" /> : null}

            {streaming ? (
              <div className="msg ai">
                <div className="who">F</div>
                <div className="body">
                  <div className="name">
                    Forge 助手
                    {streaming.status === 'streaming' ? <span className="muted">正在检索并生成…</span> : null}
                    {streaming.confidence ? (
                      <Tag color={streaming.confidence === 'low' ? 'orange' : 'blue'} bordered={false}>
                        {CONFIDENCE_LABEL[streaming.confidence] ?? streaming.confidence}
                      </Tag>
                    ) : null}
                    {mockMode ? <Tag bordered={false}>Mock</Tag> : null}
                  </div>
                  {streaming.status === 'error' ? (
                    <Alert
                      type="error"
                      showIcon
                      message="回答生成失败"
                      description={
                        <div>
                          <div>{streaming.error}</div>
                          <div className="msg-actions">
                            <Button size="small" onClick={() => setDraft(streaming.question)}>
                              重新编辑问题
                            </Button>
                          </div>
                        </div>
                      }
                    />
                  ) : (
                    <>
                      <div className="bubble answer-bubble">
                        {streaming.answer}
                        {streaming.status === 'streaming' ? <span className="streaming-cursor">▍</span> : null}
                      </div>
                      <CitationList citations={streaming.citations} onOpenAll={() => setRefsOpen(true)} />
                    </>
                  )}
                </div>
              </div>
            ) : null}

            {messagesQuery.isError && messages.length === 0 ? (
              <ErrorState
                error={messagesQuery.error}
                onRetry={() => void messagesQuery.refetch()}
                compact
              />
            ) : null}
            <div ref={chatEndRef} />
          </div>

          <div className="composer">
            <div className="composer-box">
              <Input.TextArea
                value={draft}
                onChange={(event) => setDraft(event.target.value)}
                onKeyDown={(event) => {
                  if (event.key === 'Enter' && !event.shiftKey) {
                    event.preventDefault();
                    void send();
                  }
                }}
                autoSize={{ minRows: 2, maxRows: 5 }}
                variant="borderless"
                placeholder="继续追问，或换个方式描述你的问题…"
              />
              <div className="composer-row">
                <span className="hint">Enter 发送 / Shift+Enter 换行 · 答案由 AI 生成，请注意核对引用</span>
                <Button
                  type="primary"
                  size="small"
                  icon={<SendOutlined />}
                  loading={busy}
                  disabled={!draft.trim() || busy}
                  onClick={() => void send()}
                >
                  发送
                </Button>
              </div>
            </div>
            <div className="sugg">
              {EXAMPLES.slice(0, 3).map((example) => (
                <button key={example} type="button" onClick={() => setDraft(example)}>
                  {example}
                </button>
              ))}
            </div>
          </div>
        </Card>
      </div>

      <Drawer
        title={`本会话引用（${latestCitations.length}）`}
        placement="right"
        width={420}
        open={refsOpen}
        onClose={() => setRefsOpen(false)}
      >
        {latestCitations.length === 0 ? (
          <Empty
            image={Empty.PRESENTED_IMAGE_SIMPLE}
            description={
              <div className="empty-copy">
                <div className="empty-title">当前会话没有引用</div>
                <div className="empty-desc">引用只会随真实检索结果返回；无命中时答案会明确说明没有依据。</div>
              </div>
            }
          />
        ) : (
          <div className="citation-drawer">
            {latestCitations.map((citation) => (
              <Card key={citation.chunkId} size="small" title={`[${citation.index}] ${citation.documentTitle}`}>
                <div className="citation-snippet">{citation.snippet}</div>
                <div className="citation-meta">
                  {citation.kbName} · 相似度 {citation.score.toFixed(2)} · 分块 #{citation.seq + 1}
                </div>
              </Card>
            ))}
          </div>
        )}
      </Drawer>

      <Modal
        title="转人工 · 创建工单"
        open={handoffOpen}
        onCancel={() => setHandoffOpen(false)}
        onOk={() => void submitHandoff()}
        okText="提交工单"
        cancelText="取消"
        confirmLoading={createTicket.isPending}
        okButtonProps={{ disabled: !selectedId }}
      >
        <Space direction="vertical" size={12} style={{ width: '100%' }}>
          <div className="mini-empty">
            <div className="mini-empty-title">将自动带入当前会话</div>
            <div className="mini-empty-desc">
              最近问题：{lastQuestion || '—'}；引用 {latestCitations.length} 条。工单创建后坐席可在详情页看到会话快照。
            </div>
          </div>
          <div>
            <div className="mini-empty-title">工单类型</div>
            <Select
              style={{ width: '100%', marginTop: 6 }}
              value={handoffType}
              onChange={setHandoffType}
              options={TICKET_TYPES.map((value) => ({ value, label: ticketTypeLabel(value) }))}
            />
          </div>
          <div>
            <div className="mini-empty-title">一句话补充（可选）</div>
            <Input.TextArea
              style={{ marginTop: 6 }}
              value={handoffNote}
              onChange={(event) => setHandoffNote(event.target.value)}
              autoSize={{ minRows: 3, maxRows: 6 }}
              maxLength={1000}
              showCount
              placeholder="例如：客户要求今天内回复，涉及退款审批"
            />
          </div>
        </Space>
      </Modal>
    </div>
  );
}
