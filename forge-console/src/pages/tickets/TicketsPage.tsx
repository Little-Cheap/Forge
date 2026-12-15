import { useState } from 'react';
import { DownloadOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Select, Space, Table, Tag, Tooltip } from 'antd';
import type { TableColumnsType } from 'antd';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, NotImplementedNotice } from '@/components/StateBlocks';

interface TicketRow {
  id: string;
}

const QUEUES = [
  { key: 'mine', label: '我的待办', desc: '指派给我或我组的' },
  { key: 'unassigned', label: '未指派', desc: '先进先出，可按优先级抢单' },
  { key: 'group', label: '我的组 · HR 共享服务', desc: '含组内他人处理中' },
  { key: 'overdue', label: '已超时', desc: '超 SLA 未响应或未解决' },
  { key: 'approval', label: '待我审批', desc: '高风险回复外发' },
  { key: 'all', label: '全部工单', desc: '按权限过滤' },
];

const STATS = [
  { label: '我的待办', hint: '接口接入后按指派与组权限统计' },
  { label: '已超时', hint: '按 SLA 剩余时间为负统计' },
  { label: '今日解决', hint: '含一次解决率口径' },
  { label: '平均首次响应', hint: '首次响应时间中位数' },
];

const COLUMNS: TableColumnsType<TicketRow> = [
  { title: '工单', dataIndex: 'id', key: 'id', width: 320, render: (value: string) => value },
  { title: '类型', key: 'type', width: 80 },
  { title: '优先级', key: 'priority', width: 80 },
  { title: '状态', key: 'status', width: 100 },
  { title: '提交人', key: 'requester', width: 96 },
  { title: '处理人', key: 'assignee', width: 96 },
  { title: 'SLA 剩余', key: 'sla', width: 132 },
  { title: '更新时间', key: 'updatedAt', width: 120 },
];

export function TicketsPage() {
  const [queue, setQueue] = useState('mine');
  const [status, setStatus] = useState('全部');
  const [priority, setPriority] = useState('全部');
  const [source, setSource] = useState('全部');

  const applied = [status, priority, source].filter((value) => value !== '全部').length;

  return (
    <div>
      <PageHeader
        title="工单工作台"
        description="按 SLA 剩余时间排序，超时工单置顶标红。AI 摘要与建议回复在工单详情右栏；V1 来源区分 Web 问答、飞书单聊与飞书群聊。"
        actions={
          <Space wrap>
            <Tooltip title="工单接口尚未接入">
              <Button icon={<ReloadOutlined />} disabled>
                批量领取
              </Button>
            </Tooltip>
            <Tooltip title="审计导出接口尚未接入">
              <Button icon={<DownloadOutlined />} disabled>
                导出
              </Button>
            </Tooltip>
            <Tooltip title="工单创建接口尚未接入">
              <Button type="primary" icon={<PlusOutlined />} disabled>
                新建工单
              </Button>
            </Tooltip>
          </Space>
        }
      />

      <NotImplementedNotice
        feature="工单工作台"
        endpoint="GET /api/v1/tickets"
        milestone="M4 客服工单闭环"
        extra={<span>指标、队列计数与列表均保持 0 / 空状态；筛选控件可用，但不会伪造工单数据。</span>}
      />

      <div className="stat-grid mt16">
        {STATS.map((item) => (
          <div className="stat" key={item.label}>
            <div className="k">{item.label}</div>
            <div className="v muted-value">—</div>
            <div className="d">{item.hint}</div>
          </div>
        ))}
      </div>

      <div className="tickets-layout mt16">
        <Card className="surface-card" title="队列" styles={{ body: { padding: 8 } }}>
          <div className="queue-list">
            {QUEUES.map((item) => (
              <button
                key={item.key}
                type="button"
                className={`queue-item${queue === item.key ? ' active' : ''}`}
                onClick={() => setQueue(item.key)}
              >
                <span className="queue-label">
                  {item.label}
                  <span className="queue-count">—</span>
                </span>
                <span className="queue-desc">{item.desc}</span>
              </button>
            ))}
          </div>
          <div className="card-foot-note">SLA：P0 30 分 / P1 2 时 / P2 8 时 / P3 24 时</div>
        </Card>

        <Card
          className="surface-card"
          title="工单列表"
          extra={
            <Space wrap size={8}>
              {applied > 0 ? <Tag color="blue">已应用 {applied} 个筛选</Tag> : null}
              <Select
                size="small"
                value={status}
                onChange={setStatus}
                style={{ width: 118 }}
                options={['全部', '待处理', '处理中', '待审批', '待确认', '已解决', '已关闭'].map(
                  (value) => ({
                    value,
                    label: `状态：${value}`,
                  }),
                )}
              />
              <Select
                size="small"
                value={priority}
                onChange={setPriority}
                style={{ width: 112 }}
                options={['全部', 'P0', 'P1', 'P2', 'P3'].map((value) => ({
                  value,
                  label: `优先级：${value}`,
                }))}
              />
              <Select
                size="small"
                value={source}
                onChange={setSource}
                style={{ width: 120 }}
                options={['全部', 'Web 问答', '飞书单聊', '飞书群聊', '手工创建'].map((value) => ({
                  value,
                  label: `来源：${value}`,
                }))}
              />
            </Space>
          }
          styles={{ body: { padding: 0 } }}
        >
          <Table<TicketRow>
            rowKey="id"
            columns={COLUMNS}
            dataSource={[]}
            pagination={false}
            scroll={{ x: 1080 }}
            locale={{
              emptyText: (
                <EmptyState
                  title="暂无工单数据"
                  description="工单接口尚未实现。接入后会按当前队列与筛选条件加载真实工单，并按 SLA 剩余时间升序展示。"
                  endpoint="GET /api/v1/tickets?status=&priority=&source="
                />
              ),
            }}
          />
          <div className="table-foot">
            <span>已选 0 项 · 共 0 张工单</span>
            <Space size={6}>
              <Button size="small" disabled>
                上一页
              </Button>
              <Tag>1 / 1</Tag>
              <Button size="small" disabled>
                下一页
              </Button>
            </Space>
          </div>
        </Card>
      </div>
    </div>
  );
}
