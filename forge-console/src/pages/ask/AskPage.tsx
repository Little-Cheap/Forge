import { useState } from 'react';
import {
  BulbOutlined,
  CustomerServiceOutlined,
  FileTextOutlined,
  PaperClipOutlined,
  PlusOutlined,
  SendOutlined,
} from '@ant-design/icons';
import { Alert, App, Button, Card, Drawer, Empty, Input, Select, Space, Tag, Tooltip } from 'antd';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, NotImplementedNotice } from '@/components/StateBlocks';
import { createId } from '@/lib/id';

interface LocalMessage {
  id: string;
  role: 'user' | 'placeholder';
  content: string;
  at: string;
}

const EXAMPLES = [
  '试用期年假怎么算？',
  '报销单据需要哪些材料？',
  '客户要开专票怎么走流程？',
  '远程办公申请条件是什么？',
  '设备借用与归还时限？',
];

function nowText(): string {
  return new Date().toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' });
}

export function AskPage() {
  const { message: notification } = App.useApp();
  const [messages, setMessages] = useState<LocalMessage[]>([]);
  const [draft, setDraft] = useState('');
  const [refsOpen, setRefsOpen] = useState(false);

  const send = () => {
    const text = draft.trim();
    if (!text) {
      return;
    }
    const at = nowText();
    setMessages((current) => [
      ...current,
      { id: createId(), role: 'user', content: text, at },
      { id: createId(), role: 'placeholder', content: text, at },
    ]);
    setDraft('');
  };

  const startNewSession = () => {
    setMessages([]);
    setDraft('');
    notification.info('已清空本地会话视图；服务端会话接口尚未接入，不会创建远端会话');
  };

  return (
    <div>
      <PageHeader
        title="问答"
        description="答案只基于你可访问的知识库生成，每条结论都可溯源；不确定时会直接告诉你。飞书单聊与群内 @机器人 复用同一份权限、会话与引用。"
        actions={
          <Space wrap>
            <Tooltip title="知识库接口尚未接入，当前仅能按开发身份访问">
              <Select
                disabled
                value="按我的权限"
                style={{ width: 210 }}
                options={[{ value: '按我的权限', label: '知识范围：按我的权限' }]}
              />
            </Tooltip>
            <Button type="primary" icon={<PlusOutlined />} onClick={startNewSession}>
              新会话
            </Button>
          </Space>
        }
      />

      <div className="ask-layout">
        <Card
          className="surface-card"
          title="最近会话"
          extra={
            <Button size="small" type="text" disabled>
              全部
            </Button>
          }
          styles={{ body: { padding: 8 } }}
        >
          <EmptyState
            title="还没有会话"
            description="问答与会话接口（forge-runtime M3）尚未实现，接入后会在这里显示历史会话、引用数与转工单状态。"
            endpoint="GET /api/v1/sessions"
          />
          <div className="card-foot-note">共 0 个会话 · 会话与工单保留 ≥ 180 天</div>
        </Card>

        <Card
          className="surface-card ask-card"
          title={
            <Space size={8}>
              <span>问答会话</span>
              <Tag color="default">服务未接入</Tag>
            </Space>
          }
          extra={
            <Space size={8} wrap>
              <Button size="small" icon={<FileTextOutlined />} onClick={() => setRefsOpen(true)}>
                引用（0）
              </Button>
              <Tooltip title="附件上传接口尚未接入">
                <Button size="small" icon={<PaperClipOutlined />} disabled>
                  附件
                </Button>
              </Tooltip>
              <Tooltip title="转人工依赖工单接口，尚未接入">
                <Button size="small" icon={<CustomerServiceOutlined />} disabled>
                  转人工
                </Button>
              </Tooltip>
            </Space>
          }
          styles={{ body: { padding: 0 } }}
        >
          <div className="ask-notice">
            <NotImplementedNotice
              feature="问答与会话"
              endpoint="POST /api/v1/sessions/{id}/messages"
              milestone="M3 Agent 运行时"
              extra={
                <span>发送问题后只在本地显示占位说明，不会调用模型、不会生成引用，也不会写入会话记录。</span>
              }
            />
          </div>

          <div className="ask-chat">
            {messages.length === 0 ? (
              <div className="ask-welcome">
                <div className="ask-hero-mark">F</div>
                <h2>你好，我是 Forge 助手</h2>
                <p>
                  我会先检索你有权限访问的知识，再基于引用回答；没有可靠依据时会明确说不确定，并给出转人工入口。
                </p>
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
            ) : (
              messages.map((item) =>
                item.role === 'user' ? (
                  <div key={item.id} className="msg user">
                    <div className="who">我</div>
                    <div className="body">
                      <div className="name">
                        你 · Web <span className="muted">{item.at}</span>
                      </div>
                      <div className="bubble">{item.content}</div>
                    </div>
                  </div>
                ) : (
                  <div key={item.id} className="msg ai">
                    <div className="who">F</div>
                    <div className="body">
                      <div className="name">
                        Forge 助手 <span className="muted">{item.at}</span>
                      </div>
                      <Alert
                        type="warning"
                        showIcon
                        message="问答服务尚未接入，本次问题未发送，也没有生成答案或引用"
                        description={
                          <div>
                            你的输入只保留在当前页面。接入 forge-runtime
                            的会话与消息接口后，这里会展示流式答案、可点击引用、反馈与一键转工单。
                            <div className="msg-actions">
                              <Button size="small" disabled>
                                转人工 / 提工单
                              </Button>
                              <Button size="small" disabled>
                                换个问法再试
                              </Button>
                              <span className="muted">工单接口尚未实现</span>
                            </div>
                          </div>
                        }
                      />
                    </div>
                  </div>
                ),
              )
            )}
          </div>

          <div className="composer">
            <div className="composer-box">
              <Input.TextArea
                value={draft}
                onChange={(event) => setDraft(event.target.value)}
                onKeyDown={(event) => {
                  if (event.key === 'Enter' && !event.shiftKey) {
                    event.preventDefault();
                    send();
                  }
                }}
                autoSize={{ minRows: 2, maxRows: 5 }}
                variant="borderless"
                placeholder="继续追问，或换个方式描述你的问题…（当前不会发送到后端）"
              />
              <div className="composer-row">
                <Tooltip title="附件接口尚未接入">
                  <Button type="text" size="small" icon={<PaperClipOutlined />} disabled />
                </Tooltip>
                <span className="hint">Enter 发送 / Shift+Enter 换行 · 答案由 AI 生成，请注意核对引用</span>
                <Button
                  type="primary"
                  size="small"
                  icon={<SendOutlined />}
                  disabled={!draft.trim()}
                  onClick={send}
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
        title="本会话引用"
        placement="right"
        width={380}
        open={refsOpen}
        onClose={() => setRefsOpen(false)}
      >
        <Empty
          image={Empty.PRESENTED_IMAGE_SIMPLE}
          description={
            <div className="empty-copy">
              <div className="empty-title">当前会话没有引用</div>
              <div className="empty-desc">
                引用只会随真实答案返回；接入后会展示文档名、片段、更新时间与原文入口。
              </div>
            </div>
          }
        />
      </Drawer>
    </div>
  );
}
