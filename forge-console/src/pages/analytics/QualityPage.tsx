import { useMemo, useState } from 'react';
import { DownloadOutlined, ReloadOutlined } from '@ant-design/icons';
import { Alert, App, Button, Card, DatePicker, Select, Skeleton, Space, Table, Tag, Tooltip } from 'antd';
import type { TableColumnsType } from 'antd';
import type { EChartsCoreOption } from 'echarts/core';
import dayjs from 'dayjs';
import type { Dayjs } from 'dayjs';
import { MetricChart } from '@/components/MetricChart';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState } from '@/components/StateBlocks';
import {
  useChannelHealth,
  useDownloadReport,
  useMe,
  useQualityMetrics,
} from '@/api/queries';
import type {
  QualityBucket,
  QualityChannelBucket,
  QualityFallbackQuestion,
  QualityQuery,
} from '@/api/types';
import { formatRelative } from '@/lib/format';
import {
  feedbackReasonLabel,
  sessionChannelLabel,
  ticketPriorityLabel,
  ticketSourceLabel,
  ticketStatusLabel,
} from '@/lib/labels';

const VIEW_ROLES = new Set([
  'tenant_admin',
  'tenant_owner',
  'operator',
  'service_agent',
  'service_supervisor',
]);

type RangeValue = [Dayjs, Dayjs];

const COLOR_SESSIONS = '#4f46e5';
const COLOR_MESSAGES = '#1f6feb';
const COLOR_TICKETS = '#0e9f6e';
const COLOR_BALANCED = '#c2740b';

function percent(rate: number | null): string {
  return rate === null ? '—' : `${(rate * 100).toFixed(1)}%`;
}

function minutes(seconds: number | null): string {
  if (seconds === null) {
    return '—';
  }
  const value = seconds / 60;
  return value >= 60 ? `${(value / 60).toFixed(1)} 小时` : `${value.toFixed(1)} 分钟`;
}

function Stat({ label, value, hint }: { label: string; value: string; hint: string }) {
  return (
    <div className="stat">
      <div className="k">{label}</div>
      <div className="v">{value}</div>
      <div className="d">{hint}</div>
    </div>
  );
}

export function QualityPage() {
  const { message: toast } = App.useApp();
  const me = useMe();
  const allowed = Boolean(me.data?.roles.some((role) => VIEW_ROLES.has(role)));
  const [range, setRange] = useState<RangeValue>([
    dayjs().subtract(6, 'day').startOf('day'),
    dayjs().startOf('day'),
  ]);
  const [channel, setChannel] = useState<'' | 'web' | 'feishu'>('');

  const query: QualityQuery = useMemo(
    () => ({
      from: range[0].format('YYYY-MM-DD'),
      to: range[1].format('YYYY-MM-DD'),
      channel: channel || undefined,
    }),
    [range, channel],
  );
  const metricsQuery = useQualityMetrics(query);
  const health = useChannelHealth();
  const download = useDownloadReport();

  const metrics = metricsQuery.data;
  const overview = metrics?.overview;
  const trend = useMemo(() => metrics?.trend ?? [], [metrics]);
  const hasTrend = trend.some(
    (point) => point.sessions + point.messages + point.tickets > 0,
  );

  const sessionsOption: EChartsCoreOption = useMemo(
    () => ({
      color: [COLOR_SESSIONS, COLOR_MESSAGES],
      grid: { left: 48, right: 24, top: 36, bottom: 32 },
      tooltip: { trigger: 'axis' },
      legend: { top: 4, textStyle: { color: '#6b7a90', fontSize: 11 } },
      xAxis: {
        type: 'category',
        data: trend.map((point) => point.date),
        axisLabel: { color: '#94a3b8', fontSize: 11 },
        axisLine: { lineStyle: { color: '#e5e9f2' } },
      },
      yAxis: {
        type: 'value',
        min: 0,
        axisLabel: { color: '#94a3b8', fontSize: 11 },
        splitLine: { lineStyle: { color: '#eef1f7' } },
      },
      series: [
        { name: '会话量', type: 'line', smooth: true, showSymbol: false, data: trend.map((p) => p.sessions) },
        { name: '消息量', type: 'line', smooth: true, showSymbol: false, data: trend.map((p) => p.messages) },
      ],
    }),
    [trend],
  );

  const ticketTrendOption: EChartsCoreOption = useMemo(
    () => ({
      color: [COLOR_BALANCED, COLOR_TICKETS],
      grid: { left: 48, right: 24, top: 36, bottom: 32 },
      tooltip: { trigger: 'axis' },
      legend: { top: 4, textStyle: { color: '#6b7a90', fontSize: 11 } },
      xAxis: {
        type: 'category',
        data: trend.map((point) => point.date),
        axisLabel: { color: '#94a3b8', fontSize: 11 },
        axisLine: { lineStyle: { color: '#e5e9f2' } },
      },
      yAxis: {
        type: 'value',
        min: 0,
        axisLabel: { color: '#94a3b8', fontSize: 11 },
        splitLine: { lineStyle: { color: '#eef1f7' } },
      },
      series: [
        { name: '新建工单', type: 'bar', barMaxWidth: 22, data: trend.map((p) => p.tickets) },
        { name: '已解决', type: 'bar', barMaxWidth: 22, data: trend.map((p) => p.resolvedTickets) },
      ],
    }),
    [trend],
  );

  const channelOption: EChartsCoreOption = useMemo(() => {
    const channels = metrics?.channelDistribution ?? [];
    return {
      color: [COLOR_SESSIONS, COLOR_BALANCED, COLOR_MESSAGES, COLOR_TICKETS],
      tooltip: { trigger: 'item', formatter: '{b}: {c}（{d}%）' },
      legend: { bottom: 0, textStyle: { color: '#6b7a90', fontSize: 11 } },
      series: [
        {
          type: 'pie',
          radius: ['42%', '68%'],
          center: ['50%', '44%'],
          label: { fontSize: 11, color: '#475569' },
          data: channels.map((bucket) => ({
            name: sessionChannelLabel(bucket.channel),
            value: bucket.sessions,
          })),
        },
      ],
    };
  }, [metrics]);

  const statusOption: EChartsCoreOption = useMemo(() => {
    const buckets = metrics?.ticketByStatus ?? [];
    return {
      color: [COLOR_SESSIONS],
      grid: { left: 88, right: 24, top: 12, bottom: 24 },
      tooltip: { trigger: 'axis' },
      xAxis: {
        type: 'value',
        min: 0,
        axisLabel: { color: '#94a3b8', fontSize: 11 },
        splitLine: { lineStyle: { color: '#eef1f7' } },
      },
      yAxis: {
        type: 'category',
        data: buckets.map((bucket) => ticketStatusLabel(bucket.key)),
        axisLabel: { color: '#475569', fontSize: 11 },
        axisLine: { lineStyle: { color: '#e5e9f2' } },
      },
      series: [{ type: 'bar', barMaxWidth: 18, data: buckets.map((bucket) => bucket.count) }],
    };
  }, [metrics]);

  const negativeOption: EChartsCoreOption = useMemo(() => {
    const buckets = metrics?.negativeFeedbackReasons ?? [];
    return {
      color: ['#d92d20'],
      grid: { left: 88, right: 24, top: 12, bottom: 24 },
      tooltip: { trigger: 'axis' },
      xAxis: {
        type: 'value',
        min: 0,
        axisLabel: { color: '#94a3b8', fontSize: 11 },
        splitLine: { lineStyle: { color: '#eef1f7' } },
      },
      yAxis: {
        type: 'category',
        data: buckets.map((bucket) => feedbackReasonLabel(bucket.key)),
        axisLabel: { color: '#475569', fontSize: 11 },
        axisLine: { lineStyle: { color: '#e5e9f2' } },
      },
      series: [{ type: 'bar', barMaxWidth: 18, data: buckets.map((bucket) => bucket.count) }],
    };
  }, [metrics]);

  const exportCsv = async () => {
    try {
      const filename = await download.mutateAsync({
        templateKey: 'quality_overview',
        from: query.from,
        to: query.to,
        channel: query.channel,
      });
      toast.success(`已导出 ${filename}`);
    } catch (error) {
      toast.error(`导出失败：${(error as { detail?: string }).detail ?? '请稍后重试'}`);
    }
  };

  const healthStatus = health.data?.status ?? 'UNKNOWN';
  const healthColor =
    healthStatus === 'UP'
      ? 'green'
      : healthStatus === 'DOWN'
        ? 'red'
        : healthStatus === 'OUT_OF_SERVICE'
          ? 'orange'
          : 'default';

  const channelColumns: TableColumnsType<QualityChannelBucket> = [
    { title: '渠道', dataIndex: 'channel', render: (value: string) => sessionChannelLabel(value) },
    { title: '会话量', dataIndex: 'sessions', align: 'right' },
    { title: '消息量', dataIndex: 'messages', align: 'right' },
    { title: '兜底率', dataIndex: 'fallbackRate', align: 'right', render: (value) => percent(value) },
    { title: '好评率', dataIndex: 'positiveRate', align: 'right', render: (value) => percent(value) },
    { title: '工单量', dataIndex: 'tickets', align: 'right' },
  ];

  const gapColumns: TableColumnsType<QualityFallbackQuestion> = [
    { title: '无命中问题', dataIndex: 'question', ellipsis: true },
    { title: '次数', dataIndex: 'count', width: 90, align: 'right' },
  ];

  if (!me.isLoading && me.data && !allowed) {
    return (
      <div>
        <PageHeader title="质量看板" description="指标口径与 V1 详设 §10 一致，数据来自真实会话与工单。" />
        <EmptyState
          title="当前角色无权查看质量看板"
          description="质量看板面向客服主管、坐席与租户管理员。普通成员仍可在工单工作台查看自己的工单。"
        />
      </div>
    );
  }

  return (
    <div>
      <PageHeader
        title="质量看板"
        description="会话、消息、兜底、反馈、工单与 SLA 指标全部来自真实数据；比率无样本时显示「—」，不补零。"
        actions={
          <Space wrap>
            <DatePicker.RangePicker
              value={range}
              allowClear={false}
              presets={[
                { label: '近 7 天', value: [dayjs().subtract(6, 'day').startOf('day'), dayjs().startOf('day')] },
                { label: '近 30 天', value: [dayjs().subtract(29, 'day').startOf('day'), dayjs().startOf('day')] },
                { label: '近 90 天', value: [dayjs().subtract(89, 'day').startOf('day'), dayjs().startOf('day')] },
              ]}
              onChange={(value) => {
                if (value?.[0] && value[1]) {
                  setRange([value[0].startOf('day'), value[1].startOf('day')]);
                }
              }}
            />
            <Select
              value={channel}
              onChange={setChannel}
              style={{ width: 132 }}
              options={[
                { value: '', label: '渠道：全部' },
                { value: 'web', label: 'Web' },
                { value: 'feishu', label: '飞书' },
              ]}
            />
            <Tooltip title="导出当前筛选范围的指标概览 CSV（写审计）">
              <Button
                icon={<DownloadOutlined />}
                loading={download.isPending}
                onClick={() => void exportCsv()}
              >
                导出
              </Button>
            </Tooltip>
            <Button
              icon={<ReloadOutlined />}
              loading={metricsQuery.isFetching}
              onClick={() => void metricsQuery.refetch()}
            >
              刷新
            </Button>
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
                <span className="muted">暂无已注册渠道适配器</span>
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

      {metricsQuery.isError ? (
        <div className="mt16">
          <ErrorState error={metricsQuery.error} onRetry={() => void metricsQuery.refetch()} />
        </div>
      ) : null}

      {metricsQuery.isLoading && !metrics ? (
        <div className="mt16">
          <Skeleton active paragraph={{ rows: 6 }} />
        </div>
      ) : (
        <>
          <div className="stat-grid mt16">
            <Stat
              label="会话量"
              value={overview ? overview.sessionCount.toLocaleString() : '—'}
              hint={`${metrics?.range.from ?? ''} ~ ${metrics?.range.to ?? ''}`}
            />
            <Stat
              label="消息量"
              value={overview ? overview.messageCount.toLocaleString() : '—'}
              hint={overview ? `用户 ${overview.userMessageCount} · 助手 ${overview.assistantMessageCount}` : '—'}
            />
            <Stat
              label="兜底率"
              value={overview ? percent(overview.fallbackRate) : '—'}
              hint={overview ? `${overview.fallbackAnswers} 条兜底答案` : '无命中或低置信占比'}
            />
            <Stat
              label="答案好评率"
              value={overview ? percent(overview.positiveRate) : '—'}
              hint={overview ? `👍 ${overview.positiveFeedback} · 👎 ${overview.negativeFeedback}` : '仅统计有反馈答案'}
            />
            <Stat
              label="工单量"
              value={overview ? overview.ticketCount.toLocaleString() : '—'}
              hint={overview ? `已解决 ${overview.resolvedTickets} · 一次解决率 ${percent(overview.firstResolveRate)}` : '—'}
            />
            <Stat
              label="首次响应中位数"
              value={overview ? minutes(overview.firstResponseP50Seconds) : '—'}
              hint={overview ? `SLA 达成 ${percent(overview.firstResponseSlaRate)}` : '从创建到首次公开响应'}
            />
            <Stat
              label="解决时长中位数"
              value={overview ? minutes(overview.resolutionP50Seconds) : '—'}
              hint="从创建到标记解决，使用中位数"
            />
            <Stat
              label="解决 SLA 达成率"
              value={overview ? percent(overview.resolveSlaRate) : '—'}
              hint={overview ? `${overview.resolveSlaMet} / ${overview.resolveSlaEligible} 已解决工单` : '—'}
            />
          </div>

          <div className="grid-2 mt16">
            <Card
              className="surface-card"
              title="会话与消息趋势"
              extra={<span className="muted">按自然日 · {metrics?.range.timezone ?? 'Asia/Shanghai'}</span>}
            >
              <MetricChart option={sessionsOption} empty={!hasTrend} />
            </Card>
            <Card
              className="surface-card"
              title="工单新建与解决"
              extra={<span className="muted">柱为工单量</span>}
            >
              <MetricChart option={ticketTrendOption} empty={!hasTrend} />
            </Card>
          </div>

          <div className="grid-2 mt16">
            <Card className="surface-card" title="渠道分布" extra={<span className="muted">会话量</span>}>
              <MetricChart
                option={channelOption}
                empty={!metrics?.channelDistribution.some((bucket) => bucket.sessions > 0)}
              />
            </Card>
            <Card className="surface-card" title="工单状态分布" extra={<span className="muted">按创建时间筛选</span>}>
              <MetricChart option={statusOption} empty={!metrics?.ticketByStatus.length} />
            </Card>
          </div>

          <div className="grid-2 mt16">
            <Card className="surface-card" title="知识缺口榜" extra={<span className="muted">兜底问题 Top 10</span>}>
              <Table<QualityFallbackQuestion>
                size="small"
                rowKey={(row) => row.question}
                columns={gapColumns}
                dataSource={metrics?.fallbackQuestions ?? []}
                pagination={false}
                locale={{ emptyText: '当前范围没有无命中问题' }}
              />
            </Card>
            <Card className="surface-card" title="差评归因" extra={<span className="muted">按原因标签</span>}>
              <MetricChart
                option={negativeOption}
                height={220}
                empty={!metrics?.negativeFeedbackReasons.length}
              />
            </Card>
          </div>

          <div className="grid-2 mt16">
            <Card className="surface-card" title="渠道指标明细">
              <Table<QualityChannelBucket>
                size="small"
                rowKey={(row) => row.channel}
                columns={channelColumns}
                dataSource={metrics?.channelDistribution ?? []}
                pagination={false}
                locale={{ emptyText: '当前范围没有会话数据' }}
              />
            </Card>
            <Card className="surface-card" title="工单来源与优先级">
              <div className="grid-2">
                <Table<QualityBucket>
                  size="small"
                  rowKey={(row) => row.key}
                  columns={[
                    { title: '来源', dataIndex: 'key', render: (value: string) => ticketSourceLabel(value) },
                    { title: '数量', dataIndex: 'count', width: 80, align: 'right' },
                  ]}
                  dataSource={metrics?.ticketBySource ?? []}
                  pagination={false}
                  locale={{ emptyText: '暂无工单' }}
                />
                <Table<QualityBucket>
                  size="small"
                  rowKey={(row) => row.key}
                  columns={[
                    { title: '优先级', dataIndex: 'key', render: (value: string) => ticketPriorityLabel(value) },
                    { title: '数量', dataIndex: 'count', width: 80, align: 'right' },
                  ]}
                  dataSource={metrics?.ticketByPriority ?? []}
                  pagination={false}
                  locale={{ emptyText: '暂无工单' }}
                />
              </div>
              <Alert
                className="mt12"
                type="info"
                showIcon
                message={`工单状态共 ${metrics?.ticketByStatus.length ?? 0} 类；完整明细可在报表中心按工单明细模板筛选。`}
              />
            </Card>
          </div>
        </>
      )}

      <Card className="surface-card mt16" title="指标口径" extra={<span className="muted">与 V1 详设 §10 一致</span>}>
        <ul className="note-list two-col">
          <li>
            <span className="idx">好评率</span>
            <span>👍 ÷（👍+👎），仅统计有反馈答案；无反馈不计入分母，无样本显示「—」。</span>
          </li>
          <li>
            <span className="idx">兜底率</span>
            <span>兜底答案数 ÷ 助手答案数；兜底由检索无命中或低置信触发，不调用模型编造。</span>
          </li>
          <li>
            <span className="idx">转人工率</span>
            <span>会话 mode 为 collab / human 的会话数 ÷ 总会话数，用户主动转人工也计入。</span>
          </li>
          <li>
            <span className="idx">一次解决率</span>
            <span>首次解决且未重开的工单 ÷ 已解决工单，重开次数大于 0 不计入分子。</span>
          </li>
          <li>
            <span className="idx">首次响应</span>
            <span>首次公开响应时间减创建时间的中位数；首次响应 SLA 分母含已超时未响应工单。</span>
          </li>
          <li>
            <span className="idx">SLA 达成率</span>
            <span>解决时间不晚于解决时限的已解决工单 ÷ 已解决工单；挂起扣除需单独记录，本期未实现。</span>
          </li>
          <li>
            <span className="idx">成本</span>
            <span>本期未接入模型网关 cost 汇总，看板不展示成本，避免展示未经核对的数据。</span>
          </li>
        </ul>
      </Card>
    </div>
  );
}
