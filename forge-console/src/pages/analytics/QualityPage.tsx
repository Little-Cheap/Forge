import { useState } from 'react';
import { DownloadOutlined, ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Select, Skeleton, Space, Tag, Tooltip } from 'antd';
import { useChannelHealth } from '@/api/queries';
import { EmptyChart } from '@/components/EmptyChart';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState, NotImplementedNotice } from '@/components/StateBlocks';
import { formatRelative } from '@/lib/format';

const STATS = [
  { label: '问答会话', hint: '指标接口待接入' },
  { label: '答案好评率', hint: '👍 /（👍 + 👎），仅统计有反馈答案' },
  { label: '转人工率', hint: '转人工或转工单会话 / 总会话' },
  { label: '工单一次解决率', hint: '首次解决且 48h 内未重开' },
  { label: 'SLA 达成率', hint: '承诺时限内完成 / 应达标工单' },
  { label: 'AI 参与率', hint: '有摘要或建议回复的工单占比' },
  { label: '建议回复采纳率', hint: '采纳或轻编辑后发送 / 建议生成数' },
  { label: '本周 AI 成本', hint: '按 Agent 与渠道拆分，与账单核对' },
];

const METRIC_NOTES = [
  { name: '好评率', text: '👍 ÷（👍+👎），仅统计有反馈答案，无反馈不计入分母。' },
  { name: '转人工率', text: '转人工或转工单的会话数 ÷ 总会话数，用户主动点「人工」也计入。' },
  { name: '一次解决率', text: '首次处理即解决且 48h 内未重开的工单 ÷ 已解决工单，剔除无效关闭与重复单。' },
  { name: 'SLA 达成率', text: '承诺时限内完成的工单 ÷ 应达标工单，客户原因挂起时长可扣除并需记录。' },
  { name: '采纳率', text: '采纳或轻度编辑后发送数 ÷ 建议生成数，生成失败不计入。' },
  { name: '成本', text: '按 Agent/渠道拆分，日成本与供应商账单连续比对，偏差 > 2% 触发核查。' },
];

export function QualityPage() {
  const health = useChannelHealth();
  const [range, setRange] = useState('近 7 天');
  const [channel, setChannel] = useState('渠道：全部');
  const healthStatus = health.data?.status ?? 'UNKNOWN';
  const healthColor =
    healthStatus === 'UP'
      ? 'green'
      : healthStatus === 'DOWN'
        ? 'red'
        : healthStatus === 'OUT_OF_SERVICE'
          ? 'orange'
          : 'default';

  return (
    <div>
      <PageHeader
        title="质量看板"
        description="试点期指标口径与 V1 详设 §10 一致；所有指标可下钻到会话与工单。当前分析接口尚未实现，数值保持空状态。"
        actions={
          <Space wrap>
            <Select
              value={range}
              onChange={setRange}
              style={{ width: 132 }}
              options={['近 7 天', '近 30 天', '本季度'].map((value) => ({ value, label: value }))}
            />
            <Select
              value={channel}
              onChange={setChannel}
              style={{ width: 150 }}
              options={['渠道：全部', 'Web', '飞书单聊', '飞书群聊'].map((value) => ({
                value,
                label: value,
              }))}
            />
            <Tooltip title="看板导出接口尚未实现">
              <Button icon={<DownloadOutlined />} disabled>
                导出
              </Button>
            </Tooltip>
          </Space>
        }
      />

      <Card
        className="surface-card health-strip"
        title="渠道网关健康"
        extra={
          <Space size={8}>
            {health.dataUpdatedAt ? (
              <span className="muted">
                更新于 {formatRelative(new Date(health.dataUpdatedAt).toISOString())}
              </span>
            ) : null}
            <Button
              size="small"
              icon={<ReloadOutlined />}
              loading={health.isFetching}
              onClick={() => void health.refetch()}
            >
              刷新
            </Button>
          </Space>
        }
      >
        {health.isLoading ? (
          <Skeleton active paragraph={{ rows: 2 }} />
        ) : health.isError ? (
          <ErrorState error={health.error} onRetry={() => void health.refetch()} compact />
        ) : health.data ? (
          <div className="health-grid">
            <div className="health-item">
              <span className="health-label">状态</span>
              <Tag color={healthColor}>{healthStatus}</Tag>
            </div>
            <div className="health-item">
              <span className="health-label">服务</span>
              <span>{health.data.service}</span>
            </div>
            <div className="health-item">
              <span className="health-label">环境</span>
              <Tag>{health.data.env}</Tag>
            </div>
            <div className="health-item health-item-wide">
              <span className="health-label">适配器</span>
              {health.data.adapters.length > 0 ? (
                <Space size={6} wrap>
                  {health.data.adapters.map((adapter) => (
                    <Tag key={adapter} color="blue">
                      {adapter}
                    </Tag>
                  ))}
                </Space>
              ) : (
                <span className="muted">暂无已注册渠道适配器（M6 接入飞书）</span>
              )}
            </div>
            <div className="health-item health-item-wide">
              <span className="health-label">检查项</span>
              {Object.keys(health.data.checks).length > 0 ? (
                <Space size={6} wrap>
                  {Object.entries(health.data.checks).map(([name, status]) => (
                    <Tag key={name} color={status === 'UP' ? 'green' : status === 'DOWN' ? 'red' : 'default'}>
                      {name}: {status}
                    </Tag>
                  ))}
                </Space>
              ) : (
                <span className="muted">未返回组件级检查项</span>
              )}
            </div>
          </div>
        ) : null}
      </Card>

      <div className="mt16">
        <NotImplementedNotice
          feature="质量分析指标"
          endpoint="GET /api/v1/analytics/quality"
          milestone="M4 质量看板"
          extra={<span>渠道健康来自真实的 `GET /channels/health`，其余指标与图表不会被模拟数据填充。</span>}
        />
      </div>

      <div className="stat-grid mt16">
        {STATS.map((item) => (
          <div className="stat" key={item.label}>
            <div className="k">{item.label}</div>
            <div className="v muted-value">—</div>
            <div className="d">{item.hint}</div>
          </div>
        ))}
      </div>

      <div className="grid-2 mt16">
        <Card
          className="surface-card"
          title="好评率趋势"
          extra={<span className="muted">近 7 天 · 仅统计有反馈答案</span>}
        >
          <EmptyChart type="line" />
        </Card>
        <Card
          className="surface-card"
          title="工单量与 AI 参与"
          extra={<span className="muted">近 7 天 · 柱为工单量</span>}
        >
          <EmptyChart type="bar" />
        </Card>
      </div>

      <div className="grid-2 mt16">
        <Card
          className="surface-card"
          title="知识缺口榜"
          extra={
            <Button size="small" disabled>
              批量建草稿
            </Button>
          }
        >
          <EmptyState
            title="暂无知识缺口"
            description="无命中与低置信问题聚合后会进入缺口榜，并可一键创建知识草稿。"
            endpoint="GET /api/v1/analytics/knowledge-gaps"
          />
        </Card>
        <Card className="surface-card" title="差评归因" extra={<span className="muted">按原因标签分布</span>}>
          <EmptyState
            title="暂无差评数据"
            description="负反馈必须带原因标签（不准确 / 不完整 / 过时 / 不相关），接入后可下钻到会话。"
            endpoint="GET /api/v1/analytics/negative-feedback"
          />
        </Card>
      </div>

      <div className="grid-2 mt16">
        <Card
          className="surface-card"
          title="成本归因"
          extra={<span className="muted">按 Agent 与渠道拆分</span>}
        >
          <EmptyState
            title="暂无成本数据"
            description="成本来自模型网关用量汇总，需与供应商账单连续比对。"
            endpoint="GET /api/v1/usage?groupBy=agent,channel"
          />
        </Card>
        <Card
          className="surface-card"
          title="主管质检抽样"
          extra={
            <Button size="small" disabled>
              去质检
            </Button>
          }
        >
          <EmptyState
            title="暂无质检样本"
            description="按周自动抽取会话与工单，质检结论会回流为评测集用例。"
            endpoint="GET /api/v1/analytics/quality-samples"
          />
        </Card>
      </div>

      <Card
        className="surface-card mt16"
        title="指标口径"
        extra={<span className="muted">与 V1 详设 §10 一致</span>}
      >
        <ul className="note-list two-col">
          {METRIC_NOTES.map((item) => (
            <li key={item.name}>
              <span className="idx">{item.name}</span>
              <span>{item.text}</span>
            </li>
          ))}
        </ul>
      </Card>
    </div>
  );
}
