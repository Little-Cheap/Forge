import type { ReactNode } from 'react';
import { ArrowLeftOutlined, CustomerServiceOutlined } from '@ant-design/icons';
import { Button, Card, Empty, Input, Tag, Tooltip } from 'antd';
import { useNavigate, useParams } from 'react-router-dom';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, NotImplementedNotice } from '@/components/StateBlocks';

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

export function TicketDetailPage() {
  const { id } = useParams();
  const navigate = useNavigate();
  const ticketNo = id || '未指定';

  return (
    <div>
      <PageHeader
        title="工单详情"
        description="三栏结构：左侧看上下文，中间做回复，右侧看 AI 辅助。建议回复进入编辑器而非直接发送，高风险回复需审批。"
        actions={
          <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/service/tickets')}>
            返回工作台
          </Button>
        }
      />

      <NotImplementedNotice
        feature="工单详情与审批"
        endpoint={`GET /api/v1/tickets/${ticketNo}`}
        milestone="M4 客服工单闭环"
        extra={<span>状态、SLA、AI 摘要与建议回复均不显示模拟内容，仅保留原型的信息结构。</span>}
      />

      <Card className="surface-card ticket-head-card mt16" styles={{ body: { padding: 0 } }}>
        <div className="ticket-head">
          <span className="ticket-id">#{ticketNo}</span>
          <h2>工单详情待接入</h2>
          <Tag>状态未知</Tag>
          <Tag>优先级 —</Tag>
          <div className="ticket-head-actions">
            <Tooltip title="工单接口尚未接入">
              <Button size="small" disabled>
                指派
              </Button>
            </Tooltip>
            <Tooltip title="工单接口尚未接入">
              <Button size="small" disabled>
                转出
              </Button>
            </Tooltip>
            <Tooltip title="工单接口尚未接入">
              <Button size="small" type="primary" disabled>
                标记解决
              </Button>
            </Tooltip>
          </div>
        </div>
        <div className="ticket-meta">
          <span>
            提交人 <b>—</b>
          </span>
          <span>
            来源 <b>—</b>
          </span>
          <span>
            处理人 <b>—</b>
          </span>
          <span>
            类型 <b>—</b>
          </span>
          <span>
            创建时间 <b>—</b>
          </span>
          <span>
            SLA 解决剩余 <b>—</b>
          </span>
          <span>
            AI 参与 <b>—</b>
          </span>
        </div>
      </Card>

      <div className="ticket-grid mt16">
        <div className="ticket-col">
          <Panel title="来源会话" extra={<Tag color="blue">Web</Tag>}>
            <MiniEmpty title="暂无来源会话" desc="工单从问答转人工后，这里会展示原始问题、轮次与引用。" />
          </Panel>
          <Panel title="用户历史工单">
            <MiniEmpty title="暂无历史工单" desc="接入后按提交人聚合最近工单与评价结果。" />
          </Panel>
          <Panel title="附件" extra={<Tag>0</Tag>}>
            <MiniEmpty title="暂无附件" desc="附件仅工单内部可见，不进入知识库。" />
          </Panel>
          <Panel title="相关工单">
            <MiniEmpty title="暂无相关工单" desc="相似度召回与合并关系在接入后展示。" />
          </Panel>
        </div>

        <Card
          className="surface-card"
          title="处理记录"
          extra={<Tag>0 条消息 · 0 条系统事件</Tag>}
          styles={{ body: { padding: 0 } }}
        >
          <div className="ticket-thread">
            <EmptyState
              title="暂无处理记录"
              description="工单消息流、系统事件、审批状态与内部备注依赖工单接口，当前不展示模拟对话。"
              endpoint="GET /api/v1/tickets/{id}/messages"
            />
          </div>
          <div className="composer">
            <div className="composer-box">
              <Input.TextArea
                disabled
                autoSize={{ minRows: 3, maxRows: 6 }}
                variant="borderless"
                placeholder="接入工单接口后可编辑建议回复、插入知识引用并提交审批"
              />
              <div className="composer-row">
                <Tooltip title="知识库接口尚未接入">
                  <Button size="small" disabled>
                    插入知识引用
                  </Button>
                </Tooltip>
                <span className="hint">审批通过前内容锁定，不可发送</span>
                <Button size="small" type="primary" disabled>
                  发送
                </Button>
              </div>
            </div>
            <div className="panel" style={{ marginTop: 14 }}>
              <header className="panel-hd">
                <h4>内部备注（用户不可见）</h4>
              </header>
              <div className="panel-bd">
                <MiniEmpty title="暂无内部备注" desc="内部备注永不出现在用户侧与渠道消息中。" />
              </div>
            </div>
          </div>
        </Card>

        <div className="ticket-col">
          <Panel
            title="AI 摘要"
            extra={
              <Button size="small" type="text" disabled>
                重新生成
              </Button>
            }
          >
            <MiniEmpty title="暂无 AI 摘要" desc="接入后展示现象、已尝试、诉求、影响与建议五个字段。" />
          </Panel>
          <Panel title="风险提示">
            <MiniEmpty title="暂无风险判定" desc="风险等级由工单类型、关键词与金额规则综合判定。" />
          </Panel>
          <Panel title="推荐知识" extra={<Tag>Top 3</Tag>}>
            <MiniEmpty title="暂无推荐知识" desc="检索结果会附带匹配理由与过期提示。" />
          </Panel>
          <Panel title="建议回复">
            <MiniEmpty title="暂无建议回复" desc="采纳后进入编辑器，不会直接发送给用户。" />
          </Panel>
          <Panel title="操作时间线">
            <div className="timeline-empty">
              <span className="dot" />
              <span>接入后显示分派、领取、审批与解决等事件</span>
            </div>
          </Panel>
          <Panel title="审批">
            <MiniEmpty
              title="暂无审批单"
              desc="高风险回复会转为提交审批，审批基于内容快照且提交人不能审批自己的内容。"
            />
            <Tooltip title="审批中心依赖工单接口">
              <Button size="small" icon={<CustomerServiceOutlined />} disabled block>
                打开审批中心
              </Button>
            </Tooltip>
          </Panel>
        </div>
      </div>

      <Card className="surface-card mt16">
        <Empty
          image={Empty.PRESENTED_IMAGE_SIMPLE}
          description={
            <div className="empty-copy">
              <div className="empty-title">页面结构占位</div>
              <div className="empty-desc">
                原型中的内容区、AI 辅助区与操作区已就位；接口实现后无需调整信息架构即可填充真实数据。
              </div>
            </div>
          }
        />
      </Card>
    </div>
  );
}
