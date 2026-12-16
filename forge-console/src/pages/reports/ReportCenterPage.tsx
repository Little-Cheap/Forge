import { useMemo, useState } from 'react';
import {
  DownloadOutlined,
  PlayCircleOutlined,
  PlusOutlined,
  ReloadOutlined,
  SaveOutlined,
} from '@ant-design/icons';
import {
  Alert,
  App,
  Button,
  Card,
  DatePicker,
  Form,
  Input,
  InputNumber,
  Modal,
  Popconfirm,
  Select,
  Space,
  Switch,
  Table,
  Tabs,
  Tag,
  Tooltip,
} from 'antd';
import type { TableColumnsType } from 'antd';
import dayjs from 'dayjs';
import type { Dayjs } from 'dayjs';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState } from '@/components/StateBlocks';
import {
  useCreateReportSchedule,
  useDeleteReportSchedule,
  useDownloadReport,
  useMe,
  useReportQuery,
  useReportRecipients,
  useReportRuns,
  useReportSchedules,
  useReportTemplates,
  useRetryReportRun,
  useRunReportNow,
  useUpdateReportSchedule,
} from '@/api/queries';
import type {
  ReportColumn,
  ReportFrequency,
  ReportRecipient,
  ReportRunView,
  ReportScheduleRequest,
  ReportScheduleView,
} from '@/api/types';
import { formatDateTime, formatRelative } from '@/lib/format';
import {
  reportRunStatusColor,
  reportRunStatusLabel,
  ticketPriorityLabel,
  ticketSourceLabel,
  ticketStatusLabel,
  ticketTypeLabel,
} from '@/lib/labels';

const ADMIN_ROLES = new Set(['tenant_admin', 'tenant_owner']);
const TICKET_TEMPLATES = new Set(['ticket_detail', 'ticket_breakdown', 'ticket_sla']);
const PAGE_SIZE = 20;
type RangeValue = [Dayjs, Dayjs];

interface FilterState {
  channel?: string;
  status?: string;
  priority?: string;
  source?: string;
  type?: string;
}

function renderCell(column: ReportColumn, value: unknown) {
  if (value === null || value === undefined || value === '') {
    return '—';
  }
  switch (column.type) {
    case 'PERCENT':
      return `${Number(value).toFixed(2)}%`;
    case 'NUMBER':
      return Number(value).toLocaleString();
    case 'DATETIME':
      return formatDateTime(String(value));
    case 'BOOLEAN':
      return <Tag color={value ? 'green' : 'red'}>{value ? '是' : '否'}</Tag>;
    case 'DATE':
      return String(value);
    default:
      if (column.key === 'status') {
        return ticketStatusLabel(String(value));
      }
      if (column.key === 'priority') {
        return ticketPriorityLabel(String(value));
      }
      if (column.key === 'source') {
        return ticketSourceLabel(String(value));
      }
      if (column.key === 'type') {
        return ticketTypeLabel(String(value));
      }
      return String(value);
  }
}

function scheduleRequest(schedule: ReportScheduleView, enabled = schedule.enabled): ReportScheduleRequest {
  return {
    name: schedule.name,
    templateKey: schedule.templateKey,
    channel: schedule.params.channel,
    status: schedule.params.status,
    priority: schedule.params.priority,
    source: schedule.params.source,
    type: schedule.params.type,
    frequency: schedule.frequency,
    dayOfWeek: schedule.dayOfWeek,
    hourOfDay: schedule.hourOfDay,
    timezone: schedule.timezone,
    recipients: schedule.recipients,
    enabled,
  };
}

export function ReportCenterPage() {
  const { message: toast } = App.useApp();
  const me = useMe();
  const admin = Boolean(me.data?.roles.some((role) => ADMIN_ROLES.has(role)));

  const [tab, setTab] = useState('templates');
  const [templateKey, setTemplateKey] = useState('quality_overview');
  const [range, setRange] = useState<RangeValue>([
    dayjs().subtract(6, 'day').startOf('day'),
    dayjs().startOf('day'),
  ]);
  const [filters, setFilters] = useState<FilterState>({});
  const [page, setPage] = useState(1);

  const templatesQuery = useReportTemplates();
  const reportQuery = useReportQuery({
    templateKey,
    from: range[0].format('YYYY-MM-DD'),
    to: range[1].format('YYYY-MM-DD'),
    channel: filters.channel,
    status: filters.status,
    priority: filters.priority,
    source: filters.source,
    type: filters.type,
    page,
    pageSize: PAGE_SIZE,
  });
  const download = useDownloadReport();

  const schedulesQuery = useReportSchedules(admin);
  const recipientsQuery = useReportRecipients(admin);
  const createSchedule = useCreateReportSchedule();
  const updateSchedule = useUpdateReportSchedule();
  const deleteSchedule = useDeleteReportSchedule();
  const runNow = useRunReportNow();
  const retryRun = useRetryReportRun();
  const [runsPage, setRunsPage] = useState(1);
  const runsQuery = useReportRuns({ page: runsPage, pageSize: 10 });

  const [modalOpen, setModalOpen] = useState(false);
  const [editing, setEditing] = useState<ReportScheduleView | null>(null);
  const [form] = Form.useForm();

  const templates = templatesQuery.data ?? [];
  const selectedTemplate = templates.find((template) => template.key === templateKey);
  const isTicketTemplate = TICKET_TEMPLATES.has(templateKey);
  const result = reportQuery.data;

  const reportColumns: TableColumnsType<Record<string, unknown>> = useMemo(
    () =>
      (result?.columns ?? []).map((column) => ({
        title: column.title,
        dataIndex: column.key,
        ellipsis: true,
        render: (value: unknown) => renderCell(column, value),
      })),
    [result],
  );

  const scheduleColumns: TableColumnsType<ReportScheduleView> = [
    { title: '名称', dataIndex: 'name', width: 180, ellipsis: true },
    { title: '模板', dataIndex: 'templateName', width: 150 },
    {
      title: '频率',
      key: 'frequency',
      width: 150,
      render: (_value, schedule) =>
        schedule.frequency === 'weekly'
          ? `每周 ${schedule.dayOfWeek ?? 1} ${schedule.hourOfDay}:00`
          : `每日 ${schedule.hourOfDay}:00`,
    },
    {
      title: '下次执行',
      dataIndex: 'nextRunAt',
      width: 130,
      render: (value: string | null) => (value ? formatRelative(value) : '—'),
    },
    {
      title: '上次状态',
      key: 'lastStatus',
      width: 150,
      render: (_value, schedule) =>
        schedule.lastStatus ? (
          <Tooltip title={schedule.lastError ?? undefined}>
            <Tag color={reportRunStatusColor(schedule.lastStatus)}>
              {reportRunStatusLabel(schedule.lastStatus)}
            </Tag>
          </Tooltip>
        ) : (
          <span className="muted">未执行</span>
        ),
    },
    {
      title: '启用',
      key: 'enabled',
      width: 80,
      render: (_value, schedule) => (
        <Switch
          size="small"
          checked={schedule.enabled}
          loading={updateSchedule.isPending}
          onChange={(checked) =>
            void updateSchedule
              .mutateAsync({ id: schedule.id, request: scheduleRequest(schedule, checked) })
              .then(() => toast.success(checked ? '已启用' : '已停用'))
              .catch((error) =>
                toast.error(`更新失败：${(error as { detail?: string }).detail ?? '请稍后重试'}`),
              )
          }
        />
      ),
    },
    {
      title: '操作',
      key: 'actions',
      width: 220,
      render: (_value, schedule) => (
        <Space size={4}>
          <Button
            size="small"
            icon={<PlayCircleOutlined />}
            loading={runNow.isPending}
            onClick={() =>
              void runNow
                .mutateAsync(schedule.id)
                .then((run) => toast.success(`执行完成：${reportRunStatusLabel(run.status)}`))
                .catch((error) =>
                  toast.error(`执行失败：${(error as { detail?: string }).detail ?? '请稍后重试'}`),
                )
            }
          >
            立即执行
          </Button>
          <Button size="small" onClick={() => openEdit(schedule)}>
            编辑
          </Button>
          <Popconfirm
            title="删除这个定时报表？"
            description="已生成的历史执行记录会保留，后续不再自动执行。"
            onConfirm={() =>
              void deleteSchedule
                .mutateAsync(schedule.id)
                .then(() => toast.success('已删除'))
                .catch((error) =>
                  toast.error(`删除失败：${(error as { detail?: string }).detail ?? '请稍后重试'}`),
                )
            }
          >
            <Button size="small" danger>
              删除
            </Button>
          </Popconfirm>
        </Space>
      ),
    },
  ];

  const runColumns: TableColumnsType<ReportRunView> = [
    { title: '模板', dataIndex: 'templateName', width: 140 },
    {
      title: '统计区间',
      key: 'period',
      width: 200,
      render: (_value, run) =>
        `${dayjs(run.periodStart).format('YYYY-MM-DD')} ~ ${dayjs(run.periodEnd).format('YYYY-MM-DD')}`,
    },
    {
      title: '状态',
      key: 'status',
      width: 110,
      render: (_value, run) => (
        <Tag color={reportRunStatusColor(run.status)}>{reportRunStatusLabel(run.status)}</Tag>
      ),
    },
    {
      title: '尝试',
      key: 'attempt',
      width: 80,
      render: (_value, run) => `${run.attempt}/${run.maxAttempts}`,
    },
    {
      title: '行数',
      dataIndex: 'rowCount',
      width: 80,
      render: (value: number | null) => (value === null ? '—' : value.toLocaleString()),
    },
    { title: '创建时间', dataIndex: 'createdAt', width: 150, render: (value) => formatDateTime(value) },
    {
      title: '错误',
      dataIndex: 'error',
      ellipsis: true,
      render: (value: string | null) => (value ? <span style={{ color: 'var(--red)' }}>{value}</span> : '—'),
    },
    {
      title: '操作',
      key: 'actions',
      width: 90,
      render: (_value, run) =>
        run.status === 'failed' && run.attempt < run.maxAttempts ? (
          <Button
            size="small"
            loading={retryRun.isPending}
            onClick={() =>
              void retryRun
                .mutateAsync(run.id)
                .then(() => toast.success('已重新执行'))
                .catch((error) =>
                  toast.error(`重试失败：${(error as { detail?: string }).detail ?? '请稍后重试'}`),
                )
            }
          >
            重试
          </Button>
        ) : (
          <span className="muted">—</span>
        ),
    },
  ];

  function openCreate() {
    setEditing(null);
    form.resetFields();
    form.setFieldsValue({
      templateKey,
      frequency: 'daily',
      dayOfWeek: 1,
      hourOfDay: 9,
      timezone: 'Asia/Shanghai',
      userIds: [],
      chatIds: [],
      enabled: true,
    });
    setModalOpen(true);
  }

  function openEdit(schedule: ReportScheduleView) {
    setEditing(schedule);
    form.setFieldsValue({
      name: schedule.name,
      templateKey: schedule.templateKey,
      frequency: schedule.frequency,
      dayOfWeek: schedule.dayOfWeek ?? 1,
      hourOfDay: schedule.hourOfDay,
      timezone: schedule.timezone,
      userIds: schedule.recipients.filter((item) => item.type === 'user').map((item) => item.id),
      chatIds: schedule.recipients.filter((item) => item.type === 'chat').map((item) => item.id),
      enabled: schedule.enabled,
    });
    setModalOpen(true);
  }

  async function submitSchedule() {
    const values = await form.validateFields();
    const recipients: ReportRecipient[] = [
      ...((values.userIds as string[] | undefined) ?? []).map((id) => ({ type: 'user' as const, id })),
      ...((values.chatIds as string[] | undefined) ?? []).map((id) => ({ type: 'chat' as const, id })),
    ];
    if (recipients.length === 0) {
      toast.error('至少选择一个接收人或填写一个群 ID');
      return;
    }
    const request: ReportScheduleRequest = {
      name: values.name,
      templateKey: values.templateKey,
      channel: filters.channel,
      status: filters.status,
      priority: filters.priority,
      source: filters.source,
      type: filters.type,
      frequency: values.frequency as ReportFrequency,
      dayOfWeek: values.frequency === 'weekly' ? Number(values.dayOfWeek) : null,
      hourOfDay: Number(values.hourOfDay),
      timezone: values.timezone,
      recipients,
      enabled: Boolean(values.enabled),
    };
    try {
      if (editing) {
        await updateSchedule.mutateAsync({ id: editing.id, request });
        toast.success('已保存定时报表');
      } else {
        await createSchedule.mutateAsync(request);
        toast.success('已创建定时报表');
      }
      setModalOpen(false);
      setTab('schedules');
    } catch (error) {
      toast.error(`保存失败：${(error as { detail?: string }).detail ?? '请稍后重试'}`);
    }
  }

  const memberOptions = (recipientsQuery.data ?? []).map((member) => ({
    value: member.id,
    label: member.displayName,
  }));

  const templateTab = (
    <div className="grid-2 report-layout">
      <Card className="surface-card" title="内置模板">
        {templatesQuery.isLoading ? (
          <EmptyState title="正在加载模板" />
        ) : templatesQuery.isError ? (
          <ErrorState error={templatesQuery.error} onRetry={() => void templatesQuery.refetch()} />
        ) : (
          <div className="report-template-list">
            {templates.map((template) => (
              <button
                type="button"
                key={template.key}
                className={`report-template${template.key === templateKey ? ' is-active' : ''}`}
                onClick={() => {
                  setTemplateKey(template.key);
                  if (!TICKET_TEMPLATES.has(template.key)) {
                    setFilters((current) => ({ channel: current.channel }));
                  }
                  setPage(1);
                }}
              >
                <b>{template.name}</b>
                <span>{template.description}</span>
              </button>
            ))}
          </div>
        )}
        <Alert
          className="mt12"
          type="info"
          showIcon
          message="模板是代码内置资产"
          description="列与口径由服务端维护，租户只能传时间与筛选参数；同名指标在看板与报表共用同一段 SQL。"
        />
      </Card>

      <Card
        className="surface-card"
        title={selectedTemplate?.name ?? '报表预览'}
        extra={<span className="muted">{selectedTemplate?.key ?? ''}</span>}
      >
        <Space wrap className="report-filters">
          <DatePicker.RangePicker
            value={range}
            allowClear={false}
            onChange={(value) => {
              if (value?.[0] && value[1]) {
                setRange([value[0].startOf('day'), value[1].startOf('day')]);
                setPage(1);
              }
            }}
          />
          <Select
            value={filters.channel ?? ''}
            style={{ width: 118 }}
            onChange={(value) => {
              setFilters((current) => ({ ...current, channel: value || undefined }));
              setPage(1);
            }}
            options={[
              { value: '', label: '渠道：全部' },
              { value: 'web', label: 'Web' },
              { value: 'feishu', label: '飞书' },
            ]}
          />
          {isTicketTemplate ? (
            <>
              <Select
                value={filters.status ?? ''}
                style={{ width: 118 }}
                onChange={(value) => {
                  setFilters((current) => ({ ...current, status: value || undefined }));
                  setPage(1);
                }}
                options={[
                  { value: '', label: '状态：全部' },
                  ...['pending', 'in_progress', 'pending_approval', 'pending_confirm', 'resolved', 'closed', 'transferred'].map(
                    (value) => ({ value, label: ticketStatusLabel(value) }),
                  ),
                ]}
              />
              <Select
                value={filters.priority ?? ''}
                style={{ width: 118 }}
                onChange={(value) => {
                  setFilters((current) => ({ ...current, priority: value || undefined }));
                  setPage(1);
                }}
                options={[
                  { value: '', label: '优先级：全部' },
                  ...['P0', 'P1', 'P2', 'P3'].map((value) => ({
                    value,
                    label: ticketPriorityLabel(value),
                  })),
                ]}
              />
              <Select
                value={filters.source ?? ''}
                style={{ width: 128 }}
                onChange={(value) => {
                  setFilters((current) => ({ ...current, source: value || undefined }));
                  setPage(1);
                }}
                options={[
                  { value: '', label: '来源：全部' },
                  ...['web_ask', 'feishu_dm', 'feishu_group', 'manual'].map((value) => ({
                    value,
                    label: ticketSourceLabel(value),
                  })),
                ]}
              />
              <Select
                value={filters.type ?? ''}
                style={{ width: 118 }}
                onChange={(value) => {
                  setFilters((current) => ({ ...current, type: value || undefined }));
                  setPage(1);
                }}
                options={[
                  { value: '', label: '类型：全部' },
                  ...['consult', 'incident', 'complaint', 'request', 'other'].map((value) => ({
                    value,
                    label: ticketTypeLabel(value),
                  })),
                ]}
              />
            </>
          ) : null}
          <Button icon={<ReloadOutlined />} loading={reportQuery.isFetching} onClick={() => void reportQuery.refetch()}>
            刷新
          </Button>
          <Button
            icon={<DownloadOutlined />}
            loading={download.isPending}
            onClick={() =>
              void download
                .mutateAsync({
                  templateKey,
                  from: range[0].format('YYYY-MM-DD'),
                  to: range[1].format('YYYY-MM-DD'),
                  channel: filters.channel,
                  status: filters.status,
                  priority: filters.priority,
                  source: filters.source,
                  type: filters.type,
                })
                .then((filename) => toast.success(`已导出 ${filename}`))
                .catch((error) =>
                  toast.error(`导出失败：${(error as { detail?: string }).detail ?? '请稍后重试'}`),
                )
            }
          >
            导出 CSV
          </Button>
          <Button
            type="primary"
            icon={<SaveOutlined />}
            disabled={!admin}
            onClick={openCreate}
          >
            保存为定时任务
          </Button>
        </Space>

        {reportQuery.isError ? (
          <ErrorState error={reportQuery.error} onRetry={() => void reportQuery.refetch()} />
        ) : (
          <Table<Record<string, unknown>>
            className="mt12"
            size="small"
            rowKey={(_row, index) => String(index)}
            columns={reportColumns}
            dataSource={result?.rows ?? []}
            loading={reportQuery.isFetching}
            scroll={{ x: 'max-content' }}
            pagination={{
              current: page,
              pageSize: PAGE_SIZE,
              total: result?.total ?? 0,
              showSizeChanger: false,
              showTotal: (total) => `共 ${total} 行`,
              onChange: setPage,
            }}
            locale={{ emptyText: '当前参数没有数据；不会用示例数据填充。' }}
          />
        )}
        <div className="muted mt12">
          统计区间：{result?.range.from ?? range[0].format('YYYY-MM-DD')} ~{' '}
          {result?.range.to ?? range[1].format('YYYY-MM-DD')}（{result?.range.timezone ?? 'Asia/Shanghai'}）
          ；生成时间 {formatDateTime(result?.generatedAt)}
        </div>
      </Card>
    </div>
  );

  const schedulesTab = (
    <div>
      {!admin ? (
        <Alert
          type="warning"
          showIcon
          message="仅租户管理员可以管理定时报表"
          description="主管与坐席可以查看报表、导出 CSV；定时推送与接收人配置需要 tenant_admin / tenant_owner。"
        />
      ) : null}
      <Card
        className="surface-card mt12"
        title="定时任务"
        extra={
          <Space>
            <Button icon={<ReloadOutlined />} onClick={() => void schedulesQuery.refetch()}>
              刷新
            </Button>
            <Button type="primary" icon={<PlusOutlined />} disabled={!admin} onClick={openCreate}>
              新建定时任务
            </Button>
          </Space>
        }
      >
        {schedulesQuery.isError ? (
          <ErrorState error={schedulesQuery.error} onRetry={() => void schedulesQuery.refetch()} />
        ) : (
          <Table<ReportScheduleView>
            rowKey="id"
            size="small"
            columns={scheduleColumns}
            dataSource={schedulesQuery.data?.items ?? []}
            loading={schedulesQuery.isLoading}
            pagination={false}
            scroll={{ x: 960 }}
            locale={{ emptyText: '还没有定时报表；可从「报表模板」选择模板并保存为定时任务。' }}
          />
        )}
      </Card>

      <Card
        className="surface-card mt16"
        title="执行记录"
        extra={
          <Space>
            <span className="muted">保留每次执行与失败原因</span>
            <Button icon={<ReloadOutlined />} onClick={() => void runsQuery.refetch()}>
              刷新
            </Button>
          </Space>
        }
      >
        {runsQuery.isError ? (
          <ErrorState error={runsQuery.error} onRetry={() => void runsQuery.refetch()} />
        ) : (
          <Table<ReportRunView>
            rowKey="id"
            size="small"
            columns={runColumns}
            dataSource={runsQuery.data?.items ?? []}
            loading={runsQuery.isLoading}
            scroll={{ x: 1000 }}
            pagination={{
              current: runsPage,
              pageSize: 10,
              total: runsQuery.data?.total ?? 0,
              showSizeChanger: false,
              onChange: setRunsPage,
            }}
            locale={{ emptyText: '暂无执行记录' }}
          />
        )}
      </Card>
    </div>
  );

  return (
    <div>
      <PageHeader
        title="报表中心"
        description="内置模板 + 参数化查询 + CSV 导出 + 定时推送。所有数字来自 SQL 聚合；定时任务复用飞书出站并记录每次执行状态。"
        actions={
          <Space>
            <Tag color="blue">多租户 RLS</Tag>
            <Tag color="green">写操作审计</Tag>
          </Space>
        }
      />

      <Tabs
        activeKey={tab}
        onChange={setTab}
        items={[
          { key: 'templates', label: '报表模板', children: templateTab },
          { key: 'schedules', label: '定时任务', children: schedulesTab },
        ]}
      />

      <Modal
        title={editing ? '编辑定时报表' : '新建定时报表'}
        open={modalOpen}
        onCancel={() => setModalOpen(false)}
        onOk={() => void submitSchedule()}
        okText="保存"
        confirmLoading={createSchedule.isPending || updateSchedule.isPending}
        width={640}
        destroyOnClose
      >
        <Form form={form} layout="vertical" initialValues={{ frequency: 'daily', hourOfDay: 9 }}>
          <Form.Item name="name" label="名称" rules={[{ required: true, message: '请填写名称' }]}>
            <Input maxLength={80} placeholder="例如：客服质量日报" />
          </Form.Item>
          <Form.Item name="templateKey" label="报表模板" rules={[{ required: true }]}>
            <Select
              options={templates.map((template) => ({ value: template.key, label: template.name }))}
            />
          </Form.Item>
          <Space size={16} wrap>
            <Form.Item name="frequency" label="频率" rules={[{ required: true }]}>
              <Select
                style={{ width: 140 }}
                options={[
                  { value: 'daily', label: '每日（昨天）' },
                  { value: 'weekly', label: '每周（过去 7 天）' },
                ]}
              />
            </Form.Item>
            <Form.Item noStyle shouldUpdate={(prev, next) => prev.frequency !== next.frequency}>
              {({ getFieldValue }) =>
                getFieldValue('frequency') === 'weekly' ? (
                  <Form.Item name="dayOfWeek" label="星期" rules={[{ required: true }]}>
                    <Select
                      style={{ width: 130 }}
                      options={[
                        { value: 1, label: '周一' },
                        { value: 2, label: '周二' },
                        { value: 3, label: '周三' },
                        { value: 4, label: '周四' },
                        { value: 5, label: '周五' },
                        { value: 6, label: '周六' },
                        { value: 7, label: '周日' },
                      ]}
                    />
                  </Form.Item>
                ) : null
              }
            </Form.Item>
            <Form.Item name="hourOfDay" label="执行小时" rules={[{ required: true }]}>
              <InputNumber min={0} max={23} style={{ width: 110 }} addonAfter=":00" />
            </Form.Item>
            <Form.Item name="timezone" label="时区" rules={[{ required: true }]}>
              <Input style={{ width: 160 }} placeholder="Asia/Shanghai" />
            </Form.Item>
          </Space>
          <Form.Item
            name="userIds"
            label="接收人（需已绑定飞书身份）"
            extra={recipientsQuery.isError ? '成员目录不可用时仍可填写群 ID' : undefined}
          >
            <Select
              mode="multiple"
              allowClear
              placeholder="选择租户成员"
              options={memberOptions}
              loading={recipientsQuery.isLoading}
              optionFilterProp="label"
            />
          </Form.Item>
          <Form.Item name="chatIds" label="飞书群 ID（可选）" extra="群 chat_id，多个可分段输入">
            <Select mode="tags" tokenSeparators={[',', ' ']} placeholder="oc_xxx" />
          </Form.Item>
          <Form.Item
            name="enabled"
            label="创建后立即启用"
            valuePropName="checked"
            extra="筛选条件沿用「报表模板」页当前选择；修改筛选后重新保存即可。"
          >
            <Switch />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
