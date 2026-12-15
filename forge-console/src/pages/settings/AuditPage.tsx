import { useState } from 'react';
import { DownloadOutlined, ReloadOutlined } from '@ant-design/icons';
import {
  App,
  Button,
  Card,
  DatePicker,
  Descriptions,
  Drawer,
  Input,
  Select,
  Space,
  Table,
  Tag,
  Tooltip,
} from 'antd';
import type { TableColumnsType } from 'antd';
import type { Dayjs } from 'dayjs';
import { useAuditLogs } from '@/api/queries';
import type { AuditLogQuery, AuditLogView } from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState } from '@/components/StateBlocks';
import { formatDateTime, formatRelative, prettyJson, shortId } from '@/lib/format';
import { auditActionLabel, auditResourceLabel, auditResultLabel } from '@/lib/labels';

interface AppliedFilters {
  action?: string;
  actorId?: string;
  resourceType?: string;
  from?: string;
  to?: string;
}

type RangeValue = [Dayjs | null, Dayjs | null] | null;

const PAGE_SIZE = 20;

function resultColor(result: string): string {
  if (result === 'success') {
    return 'green';
  }
  if (result === 'denied') {
    return 'orange';
  }
  if (result === 'error') {
    return 'red';
  }
  return 'default';
}

export function AuditPage() {
  const { message } = App.useApp();
  const [actionDraft, setActionDraft] = useState('');
  const [actorDraft, setActorDraft] = useState('');
  const [resourceDraft, setResourceDraft] = useState('');
  const [rangeDraft, setRangeDraft] = useState<RangeValue>(null);
  const [applied, setApplied] = useState<AppliedFilters>({});
  const [tokenStack, setTokenStack] = useState<Array<string | undefined>>([undefined]);
  const [pageIndex, setPageIndex] = useState(0);
  const [selected, setSelected] = useState<AuditLogView | null>(null);

  const pageToken = tokenStack[pageIndex];
  const query: AuditLogQuery = {
    ...applied,
    pageSize: PAGE_SIZE,
    pageToken,
  };
  const auditQuery = useAuditLogs(query);
  const items = auditQuery.data?.items ?? [];
  const nextToken = auditQuery.data?.nextPageToken ?? null;

  const applyFilters = () => {
    const from = rangeDraft?.[0] ?? null;
    const to = rangeDraft?.[1] ?? null;
    setApplied({
      action: actionDraft.trim() || undefined,
      actorId: actorDraft.trim() || undefined,
      resourceType: resourceDraft || undefined,
      from: from ? from.toISOString() : undefined,
      to: to ? to.toISOString() : undefined,
    });
    setTokenStack([undefined]);
    setPageIndex(0);
  };

  const resetFilters = () => {
    setActionDraft('');
    setActorDraft('');
    setResourceDraft('');
    setRangeDraft(null);
    setApplied({});
    setTokenStack([undefined]);
    setPageIndex(0);
  };

  const nextPage = () => {
    if (!nextToken) {
      return;
    }
    setTokenStack((current) => {
      const next = [...current];
      next[pageIndex + 1] = nextToken;
      return next;
    });
    setPageIndex((current) => current + 1);
  };

  const columns: TableColumnsType<AuditLogView> = [
    {
      title: '时间',
      dataIndex: 'occurredAt',
      key: 'occurredAt',
      width: 168,
      render: (value: string) => (
        <div>
          <div>{formatRelative(value)}</div>
          <div className="muted mono-cell">{formatDateTime(value)}</div>
        </div>
      ),
    },
    {
      title: '动作',
      dataIndex: 'action',
      key: 'action',
      width: 190,
      render: (value: string) => (
        <div>
          <div>{auditActionLabel(value)}</div>
          <div className="muted mono-cell">{value}</div>
        </div>
      ),
    },
    {
      title: '操作人',
      dataIndex: 'actorId',
      key: 'actorId',
      width: 200,
      render: (_value: string, row) => (
        <div>
          <div>{row.actorName || shortId(row.actorId, 12)}</div>
          <div className="muted mono-cell">
            {row.actorType} · {shortId(row.actorId, 12)}
          </div>
        </div>
      ),
    },
    {
      title: '资源',
      dataIndex: 'resourceType',
      key: 'resourceType',
      width: 190,
      render: (value: string, row) => (
        <div>
          <div>{auditResourceLabel(value)}</div>
          <div className="muted mono-cell">{row.resourceId ? shortId(row.resourceId, 18) : '—'}</div>
        </div>
      ),
    },
    {
      title: '结果',
      dataIndex: 'result',
      key: 'result',
      width: 92,
      render: (value: string) => <Tag color={resultColor(value)}>{auditResultLabel(value)}</Tag>,
    },
    {
      title: '来源 IP',
      dataIndex: 'ip',
      key: 'ip',
      width: 132,
      render: (value: string | null) => <span className="mono-cell">{value || '—'}</span>,
    },
    {
      title: 'Request ID',
      dataIndex: 'requestId',
      key: 'requestId',
      width: 190,
      render: (value: string | null) => <span className="mono-cell">{value ? shortId(value, 20) : '—'}</span>,
    },
    {
      title: '',
      key: 'detail',
      width: 72,
      render: (_value, row) => (
        <Button
          size="small"
          type="link"
          onClick={(event) => {
            event.stopPropagation();
            setSelected(row);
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
        title="审计日志"
        description="审计只追加、不可删除，仅返回当前租户记录。支持按动作、操作人、资源类型与时间检索；导出接口尚未实现。"
        actions={
          <Space wrap>
            <Tooltip title="按当前筛选重新查询">
              <Button
                icon={<ReloadOutlined />}
                loading={auditQuery.isFetching}
                onClick={() => void auditQuery.refetch()}
              >
                刷新
              </Button>
            </Tooltip>
            <Tooltip title="POST /api/v1/audit-logs:export 尚未实现">
              <Button icon={<DownloadOutlined />} disabled>
                导出
              </Button>
            </Tooltip>
          </Space>
        }
      />

      <Card className="surface-card" title="筛选条件">
        <Space wrap size={10}>
          <Input
            allowClear
            value={actionDraft}
            onChange={(event) => setActionDraft(event.target.value)}
            placeholder="动作，如 feature.flag.update"
            style={{ width: 230 }}
          />
          <Input
            allowClear
            value={actorDraft}
            onChange={(event) => setActorDraft(event.target.value)}
            placeholder="操作人 UUID"
            style={{ width: 290 }}
          />
          <Select
            value={resourceDraft}
            onChange={setResourceDraft}
            style={{ width: 150 }}
            options={[
              { value: '', label: '资源类型：全部' },
              { value: 'tenant', label: '租户' },
              { value: 'feature_flag', label: '功能开关' },
            ]}
          />
          <DatePicker.RangePicker
            value={rangeDraft}
            onChange={(values) => setRangeDraft(values as RangeValue)}
            showTime
            placeholder={['开始时间', '结束时间']}
          />
          <Button type="primary" onClick={applyFilters}>
            查询
          </Button>
          <Button onClick={resetFilters}>重置</Button>
        </Space>
        <div className="filter-hint">
          后端对 <code>action</code>、<code>actorId</code>、<code>resourceType</code> 做精确匹配；
          <code> from </code>含、<code> to </code>不含，分页为游标分页（pageSize 最大 100）。
        </div>
      </Card>

      {auditQuery.isError ? (
        <div className="mt16">
          <ErrorState error={auditQuery.error} onRetry={() => void auditQuery.refetch()} />
        </div>
      ) : null}

      <Card
        className="surface-card mt16"
        title={`查询结果${items.length ? `（本页 ${items.length} 条）` : ''}`}
        styles={{ body: { padding: 0 } }}
      >
        <Table<AuditLogView>
          rowKey="id"
          columns={columns}
          dataSource={items}
          loading={auditQuery.isFetching}
          pagination={false}
          scroll={{ x: 1240 }}
          onRow={(record) => ({
            onClick: () => setSelected(record),
            className: 'clickable-row',
          })}
          locale={{
            emptyText: auditQuery.isLoading ? (
              <div className="table-loading">正在加载审计日志…</div>
            ) : (
              <EmptyState
                title="没有符合条件的审计记录"
                description="只有成功的写操作会落审计。可以到功能开关页修改一个开关，再回到这里查看；也可以放宽筛选条件。"
                endpoint="GET /api/v1/audit-logs?pageSize=20"
              />
            ),
          }}
        />
        <div className="table-foot">
          <span>
            第 {pageIndex + 1} 页 · 本页 {items.length} 条 · 游标分页，不返回总数
          </span>
          <Space size={6}>
            <Button
              size="small"
              disabled={pageIndex === 0}
              onClick={() => setPageIndex((current) => Math.max(0, current - 1))}
            >
              上一页
            </Button>
            <Tag>{pageIndex + 1}</Tag>
            <Button size="small" disabled={!nextToken} onClick={nextPage}>
              下一页
            </Button>
          </Space>
        </div>
      </Card>

      <Drawer
        title={selected ? `审计详情 · seq ${selected.seq}` : '审计详情'}
        width={640}
        open={Boolean(selected)}
        onClose={() => setSelected(null)}
        extra={
          selected ? (
            <Button
              size="small"
              onClick={() => {
                void navigator.clipboard.writeText(selected.id);
                message.success('已复制审计 ID');
              }}
            >
              复制 ID
            </Button>
          ) : null
        }
      >
        {selected ? (
          <>
            <Descriptions
              size="small"
              column={1}
              bordered
              items={[
                { key: 'id', label: '审计 ID', children: <span className="mono">{selected.id}</span> },
                { key: 'seq', label: 'seq', children: selected.seq },
                { key: 'time', label: '发生时间', children: formatDateTime(selected.occurredAt) },
                {
                  key: 'action',
                  label: '动作',
                  children: `${auditActionLabel(selected.action)}（${selected.action}）`,
                },
                { key: 'actor', label: '操作人', children: `${selected.actorType} · ${selected.actorId}` },
                {
                  key: 'resource',
                  label: '资源',
                  children: `${selected.resourceType} · ${selected.resourceId ?? '—'}`,
                },
                {
                  key: 'result',
                  label: '结果',
                  children: (
                    <Tag color={resultColor(selected.result)}>{auditResultLabel(selected.result)}</Tag>
                  ),
                },
                { key: 'reason', label: '原因', children: selected.reason || '—' },
                { key: 'ip', label: '来源 IP', children: selected.ip || '—' },
                { key: 'ua', label: 'User-Agent', children: selected.userAgent || '—' },
                { key: 'request', label: 'Request ID', children: selected.requestId || '—' },
                { key: 'trace', label: 'Trace ID', children: selected.traceId || '—' },
              ]}
            />
            <h4 className="drawer-title">detail</h4>
            <pre className="json-block">{prettyJson(selected.detail)}</pre>
            <h4 className="drawer-title">哈希链</h4>
            <div className="hash-block">
              <div>
                <span className="muted">prevHash</span>
                <code>{selected.prevHash || '（链首为空）'}</code>
              </div>
              <div>
                <span className="muted">hash</span>
                <code>{selected.hash || '—'}</code>
              </div>
            </div>
          </>
        ) : null}
      </Drawer>
    </div>
  );
}
