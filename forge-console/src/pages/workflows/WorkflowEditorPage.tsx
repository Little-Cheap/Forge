import { useEffect, useMemo, useState } from 'react';
import {
  ArrowDownOutlined,
  ArrowLeftOutlined,
  ArrowUpOutlined,
  DeleteOutlined,
  PlusOutlined,
  PlayCircleOutlined,
  ReloadOutlined,
  RocketOutlined,
  SaveOutlined,
} from '@ant-design/icons';
import {
  Alert,
  App,
  AutoComplete,
  Button,
  Card,
  Divider,
  Form,
  Input,
  InputNumber,
  Modal,
  Select,
  Space,
  Table,
  Tag,
  Typography,
} from 'antd';
import type { TableColumnsType } from 'antd';
import { useNavigate, useParams } from 'react-router-dom';
import {
  useAgents,
  useCreateWorkflowVersion,
  useMe,
  usePublishWorkflowVersion,
  useTeams,
  useTriggerWorkflow,
  useUpdateWorkflow,
  useUpdateWorkflowVersion,
  useValidateWorkflowVersion,
  useWorkflow,
} from '@/api/queries';
import type {
  WorkflowIssue,
  WorkflowTriggerView,
  WorkflowValidationView,
  WorkflowVersionView,
} from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { ErrorState, LoadingBlock } from '@/components/StateBlocks';
import { formatDateTime } from '@/lib/format';

type StepType = 'mcp_tool' | 'agent' | 'team' | 'approval' | 'condition' | 'wait';
type TriggerType = 'manual' | 'webhook' | 'schedule' | 'channel';

interface TriggerForm {
  key: string;
  type: TriggerType;
  secret?: string;
  secretMasked?: string | null;
  frequency?: 'daily' | 'weekly';
  hourOfDay?: number;
  dayOfWeek?: number;
  timezone?: string;
  channel?: 'any' | 'feishu' | 'wecom';
  eventType?: string;
}

interface StepForm {
  id: string;
  name?: string;
  type: StepType;
  toolRef?: string;
  argumentsText?: string;
  compensationToolRef?: string;
  compensationArgumentsText?: string;
  targetId?: string;
  goal?: string;
  title?: string;
  description?: string;
  requiredApprovals?: number;
  approverRolesText?: string;
  expiresInSeconds?: number;
  expression?: string;
  then?: string;
  else?: string;
  seconds?: number;
  timeoutSeconds?: number;
  retries?: number;
  onError?: 'fail' | 'continue';
  next?: string;
}

const STEP_TYPE_LABELS: Record<StepType, string> = {
  mcp_tool: 'MCP 工具调用',
  agent: 'Agent 运行',
  team: '团队运行',
  approval: '人工审批',
  condition: '条件分支',
  wait: '等待',
};

const TRIGGER_TYPE_LABELS: Record<TriggerType, string> = {
  manual: '手动',
  webhook: 'Webhook（HMAC）',
  schedule: '定时（复用调度器）',
  channel: '渠道事件',
};

const DEFAULT_TIMEOUT: Record<string, number> = {
  mcp_tool: 30,
  agent: 300,
  team: 300,
};

function asRecord(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : {};
}

function asArray(value: unknown): unknown[] {
  return Array.isArray(value) ? value : [];
}

function asString(value: unknown): string {
  return value === null || value === undefined ? '' : String(value);
}

function pretty(value: unknown): string {
  return JSON.stringify(value ?? {}, null, 2);
}

function parseObjectText(text: string | undefined, label: string): Record<string, unknown> {
  if (!text || !text.trim()) {
    return {};
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    throw new Error(`${label} 不是合法 JSON`);
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw new Error(`${label} 必须是 JSON 对象`);
  }
  return parsed as Record<string, unknown>;
}

function specToForms(version: WorkflowVersionView): {
  variablesText: string;
  triggers: TriggerForm[];
  steps: StepForm[];
} {
  const spec = asRecord(version.spec);
  const triggerViews = new Map<string, WorkflowTriggerView>();
  for (const trigger of version.triggers ?? []) {
    triggerViews.set(trigger.key, trigger);
  }
  const rawTriggers = asArray(spec.triggers);
  const triggers: TriggerForm[] = rawTriggers.map((raw, index) => {
    const item = asRecord(raw);
    const type = (asString(item.type) || 'manual') as TriggerType;
    const key = asString(item.key) || `trigger${index + 1}`;
    const view = triggerViews.get(key);
    return {
      key,
      type,
      secret: '',
      secretMasked: view?.secretMasked ?? null,
      frequency: (asString(item.frequency) || 'daily') as 'daily' | 'weekly',
      hourOfDay: typeof item.hourOfDay === 'number' ? item.hourOfDay : 9,
      dayOfWeek: typeof item.dayOfWeek === 'number' ? item.dayOfWeek : 1,
      timezone: asString(item.timezone) || 'Asia/Shanghai',
      channel: (asString(item.channel) || 'any') as 'any' | 'feishu' | 'wecom',
      eventType: asString(item.eventType) || 'ticket.created',
    };
  });
  if (triggers.length === 0) {
    triggers.push({ key: 'manual', type: 'manual' });
  }
  const steps: StepForm[] = asArray(spec.steps).map((raw, index) => {
    const item = asRecord(raw);
    const type = (asString(item.type) || 'mcp_tool') as StepType;
    const compensation = asRecord(item.compensation);
    return {
      id: asString(item.id) || `s${index + 1}`,
      name: asString(item.name),
      type,
      toolRef: asString(item.toolRef),
      argumentsText: pretty(item.arguments ?? {}),
      compensationToolRef: asString(compensation.toolRef),
      compensationArgumentsText: compensation.toolRef
        ? pretty(compensation.arguments ?? {})
        : '{\n  \n}',
      targetId: asString(item.targetId),
      goal: asString(item.goal),
      title: asString(item.title),
      description: asString(item.description),
      requiredApprovals: typeof item.requiredApprovals === 'number' ? item.requiredApprovals : 1,
      approverRolesText: asArray(item.approverRoles).map((role) => String(role)).join(','),
      expiresInSeconds: typeof item.expiresInSeconds === 'number' ? item.expiresInSeconds : 1800,
      expression: asString(item.expression),
      then: asString(item.then),
      else: asString(item.else),
      seconds: typeof item.seconds === 'number' ? item.seconds : 1,
      timeoutSeconds:
        typeof item.timeoutSeconds === 'number'
          ? item.timeoutSeconds
          : DEFAULT_TIMEOUT[type] ?? 30,
      retries: typeof item.retries === 'number' ? item.retries : 0,
      onError: (asString(item.onError) === 'continue' ? 'continue' : 'fail') as 'fail' | 'continue',
      next: asString(item.next),
    };
  });
  return {
    variablesText: pretty(asRecord(spec.variables)),
    triggers,
    steps,
  };
}

function formsToSpec(
  variablesText: string,
  triggers: TriggerForm[],
  steps: StepForm[],
): Record<string, unknown> {
  const variables = parseObjectText(variablesText, '流程变量');
  const specTriggers = triggers.map((trigger) => {
    const base: Record<string, unknown> = { key: trigger.key.trim(), type: trigger.type };
    if (trigger.type === 'webhook') {
      if (trigger.secret && trigger.secret.trim()) {
        base.secret = trigger.secret.trim();
      }
    } else if (trigger.type === 'schedule') {
      base.frequency = trigger.frequency ?? 'daily';
      base.hourOfDay = trigger.hourOfDay ?? 9;
      if (base.frequency === 'weekly') {
        base.dayOfWeek = trigger.dayOfWeek ?? 1;
      }
      base.timezone = trigger.timezone || 'Asia/Shanghai';
    } else if (trigger.type === 'channel') {
      base.channel = trigger.channel ?? 'any';
      base.eventType = trigger.eventType || 'ticket.created';
    }
    return base;
  });
  const specSteps = steps.map((step) => {
    const base: Record<string, unknown> = {
      id: step.id.trim(),
      name: step.name?.trim() || undefined,
      type: step.type,
    };
    if (step.type === 'mcp_tool') {
      base.toolRef = step.toolRef?.trim();
      base.arguments = parseObjectText(step.argumentsText, `步骤 ${step.id} 的 arguments`);
      base.timeoutSeconds = step.timeoutSeconds ?? 30;
      base.retries = step.retries ?? 0;
      base.onError = step.onError ?? 'fail';
      if (step.compensationToolRef && step.compensationToolRef.trim()) {
        base.compensation = {
          toolRef: step.compensationToolRef.trim(),
          arguments: parseObjectText(
            step.compensationArgumentsText,
            `步骤 ${step.id} 的补偿参数`,
          ),
        };
      }
    } else if (step.type === 'agent' || step.type === 'team') {
      base.targetId = step.targetId?.trim();
      base.goal = step.goal;
      base.timeoutSeconds = step.timeoutSeconds ?? 300;
      base.retries = step.retries ?? 0;
      base.onError = step.onError ?? 'fail';
    } else if (step.type === 'approval') {
      base.title = step.title;
      base.description = step.description;
      base.requiredApprovals = step.requiredApprovals ?? 1;
      base.approverRoles = (step.approverRolesText ?? '')
        .split(',')
        .map((role) => role.trim())
        .filter(Boolean);
      base.expiresInSeconds = step.expiresInSeconds ?? 1800;
    } else if (step.type === 'condition') {
      base.expression = step.expression;
      base.then = step.then;
      base.else = step.else;
    } else if (step.type === 'wait') {
      base.seconds = step.seconds ?? 1;
      base.onError = step.onError ?? 'fail';
    }
    if (step.next && step.next.trim() && step.type !== 'condition') {
      base.next = step.next.trim();
    }
    return base;
  });
  return { variables, triggers: specTriggers, steps: specSteps };
}

function newStep(type: StepType, existing: StepForm[]): StepForm {
  let index = existing.length + 1;
  let id = `s${index}`;
  const used = new Set(existing.map((step) => step.id));
  while (used.has(id)) {
    index += 1;
    id = `s${index}`;
  }
  const base: StepForm = {
    id,
    name: STEP_TYPE_LABELS[type],
    type,
    timeoutSeconds: DEFAULT_TIMEOUT[type] ?? 30,
    retries: 0,
    onError: 'fail',
    next: '',
  };
  if (type === 'mcp_tool') {
    return { ...base, toolRef: '', argumentsText: '{}', compensationToolRef: '', compensationArgumentsText: '{}' };
  }
  if (type === 'agent' || type === 'team') {
    return { ...base, targetId: '', goal: '' };
  }
  if (type === 'approval') {
    return {
      ...base,
      title: '人工确认',
      description: '',
      requiredApprovals: 1,
      approverRolesText: '',
      expiresInSeconds: 1800,
    };
  }
  if (type === 'condition') {
    return { ...base, expression: '', then: '', else: '' };
  }
  return { ...base, seconds: 1 };
}

function newTrigger(existing: TriggerForm[]): TriggerForm {
  const used = new Set(existing.map((trigger) => trigger.key));
  let index = existing.length + 1;
  let key = `trigger${index}`;
  while (used.has(key)) {
    index += 1;
    key = `trigger${index}`;
  }
  return {
    key,
    type: 'manual',
    frequency: 'daily',
    hourOfDay: 9,
    dayOfWeek: 1,
    timezone: 'Asia/Shanghai',
    channel: 'any',
    eventType: 'ticket.created',
  };
}

function IssuesAlert({ validation }: { validation: WorkflowValidationView }) {
  const all: Array<WorkflowIssue & { level: string }> = [
    ...validation.errors.map((issue) => ({ ...issue, level: 'error' })),
    ...validation.warnings.map((issue) => ({ ...issue, level: 'warning' })),
  ];
  if (all.length === 0) {
    return <Alert type="success" showIcon message="校验通过，可以发布" style={{ marginBottom: 16 }} />;
  }
  return (
    <Alert
      type={validation.valid ? 'warning' : 'error'}
      showIcon
      style={{ marginBottom: 16 }}
      message={validation.valid ? '校验通过（含提示）' : '校验失败'}
      description={
        <ul style={{ margin: 0, paddingLeft: 18 }}>
          {all.map((issue, index) => (
            <li key={`${issue.path}-${index}`}>
              <code>{issue.path}</code>：{issue.message}
            </li>
          ))}
        </ul>
      }
    />
  );
}

export function WorkflowEditorPage() {
  const { id } = useParams<{ id: string }>();
  return <WorkflowEditorContent key={id} workflowId={id} />;
}

function WorkflowEditorContent({ workflowId }: { workflowId: string | undefined }) {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const workflowQuery = useWorkflow(workflowId);
  const agentsQuery = useAgents();
  const teamsQuery = useTeams();
  const meQuery = useMe();
  const createVersion = useCreateWorkflowVersion();
  const updateVersion = useUpdateWorkflowVersion();
  const validateVersion = useValidateWorkflowVersion();
  const publishVersion = usePublishWorkflowVersion();
  const updateWorkflow = useUpdateWorkflow();
  const triggerWorkflow = useTriggerWorkflow();
  const [metaForm] = Form.useForm<{ name: string; description?: string }>();

  const [selectedVersion, setSelectedVersion] = useState<number | undefined>(undefined);
  const [variablesText, setVariablesText] = useState('{}');
  const [triggers, setTriggers] = useState<TriggerForm[]>([]);
  const [steps, setSteps] = useState<StepForm[]>([]);
  const [validation, setValidation] = useState<WorkflowValidationView | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const [runOpen, setRunOpen] = useState(false);
  const [runInputText, setRunInputText] = useState('{\n  "message": "hello"\n}');
  const [runIdempotencyKey, setRunIdempotencyKey] = useState('');

  const detail = workflowQuery.data;
  const versions = useMemo(() => detail?.versions ?? [], [detail?.versions]);
  const currentVersion = useMemo(
    () => versions.find((version) => version.version === selectedVersion) ?? versions[0],
    [versions, selectedVersion],
  );
  const editable = currentVersion?.status === 'draft';

  useEffect(() => {
    if (!detail) {
      return;
    }
    if (selectedVersion == null && detail.versions.length > 0) {
      const latestDraft = detail.versions.find((version) => version.status === 'draft');
      setSelectedVersion((latestDraft ?? detail.versions[0]).version);
      return;
    }
    if (selectedVersion != null && !detail.versions.some((v) => v.version === selectedVersion)) {
      setSelectedVersion(detail.versions[0]?.version);
    }
  }, [detail, selectedVersion]);

  useEffect(() => {
    if (!detail) {
      return;
    }
    metaForm.setFieldsValue({
      name: detail.workflow.name,
      description: detail.workflow.description ?? '',
    });
  }, [detail, metaForm]);

  useEffect(() => {
    if (!currentVersion) {
      return;
    }
    const forms = specToForms(currentVersion);
    setVariablesText(forms.variablesText);
    setTriggers(forms.triggers);
    setSteps(forms.steps);
    setValidation(null);
    setActionError(null);
    // 仅在切换版本或服务端保存后刷新表单，避免覆盖正在编辑的内容。
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [currentVersion?.version, currentVersion?.updatedAt, currentVersion?.id]);

  if (workflowQuery.isError) {
    return (
      <div>
        <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/workflows')}>
          返回
        </Button>
        <ErrorState error={workflowQuery.error} onRetry={() => void workflowQuery.refetch()} />
      </div>
    );
  }
  if (workflowQuery.isLoading || !detail || !currentVersion) {
    return <LoadingBlock rows={8} />;
  }

  const workflow = detail.workflow;
  const stepOptions = steps
    .filter((step) => step.id.trim())
    .map((step) => ({ value: step.id.trim(), label: `${step.id} · ${step.name || STEP_TYPE_LABELS[step.type]}` }));
  const agentOptions = (agentsQuery.data ?? [])
    .filter((agent) => agent.status === 'active')
    .map((agent) => ({ value: agent.id, label: `${agent.name} · ${agent.key}` }));
  const teamOptions = (teamsQuery.data ?? []).map((team) => ({
    value: team.id,
    label: `${team.name} · ${team.topology}`,
  }));

  const saveDraft = async (): Promise<WorkflowVersionView | null> => {
    if (!editable) {
      return currentVersion;
    }
    setActionError(null);
    let spec: Record<string, unknown>;
    try {
      spec = formsToSpec(variablesText, triggers, steps);
    } catch (error) {
      setActionError(error instanceof Error ? error.message : '表单内容不合法');
      return null;
    }
    try {
      const saved = await updateVersion.mutateAsync({
        workflowId: workflow.id,
        version: currentVersion.version,
        request: { spec },
      });
      return saved;
    } catch (error) {
      setActionError(error instanceof Error ? error.message : '保存草稿失败');
      return null;
    }
  };

  const handleValidate = async () => {
    const saved = await saveDraft();
    if (!saved) {
      return;
    }
    try {
      const result = await validateVersion.mutateAsync({
        workflowId: workflow.id,
        version: saved.version,
      });
      setValidation(result);
      if (result.valid) {
        message.success('校验通过');
      } else {
        message.error('校验未通过，请修正后重试');
      }
    } catch (error) {
      setActionError(error instanceof Error ? error.message : '校验失败');
    }
  };

  const handlePublish = async () => {
    const saved = await saveDraft();
    if (!saved) {
      return;
    }
    try {
      await publishVersion.mutateAsync({ workflowId: workflow.id, version: saved.version });
      message.success(`v${saved.version} 已发布，发布后不可修改`);
      await workflowQuery.refetch();
    } catch (error) {
      setActionError(error instanceof Error ? error.message : '发布失败');
    }
  };

  const handleNewDraft = async () => {
    try {
      const created = await createVersion.mutateAsync({ workflowId: workflow.id });
      await workflowQuery.refetch();
      setSelectedVersion(created.version);
      message.success(`已创建草稿 v${created.version}`);
    } catch (error) {
      setActionError(error instanceof Error ? error.message : '创建草稿失败');
    }
  };

  const handleSaveMeta = async () => {
    try {
      const values = await metaForm.validateFields();
      await updateWorkflow.mutateAsync({
        workflowId: workflow.id,
        request: { name: values.name, description: values.description ?? '' },
      });
      message.success('基本信息已保存');
    } catch (error) {
      if (error instanceof Error) {
        setActionError(error.message);
      }
    }
  };

  const submitRun = async () => {
    setActionError(null);
    let input: Record<string, unknown>;
    try {
      input = parseObjectText(runInputText, '触发输入');
    } catch (error) {
      setActionError(error instanceof Error ? error.message : '触发输入不合法');
      return;
    }
    try {
      const result = await triggerWorkflow.mutateAsync({
        workflowId: workflow.id,
        input,
        idempotencyKey: runIdempotencyKey.trim() || undefined,
      });
      message.success(result.created ? '已入队执行' : '幂等键命中，返回已有运行');
      setRunOpen(false);
      navigate(`/workflows/runs/${result.run.id}`);
    } catch (error) {
      setActionError(error instanceof Error ? error.message : '触发失败');
    }
  };

  const updateStep = (index: number, patch: Partial<StepForm>) => {
    setSteps((prev) => prev.map((step, i) => (i === index ? { ...step, ...patch } : step)));
  };

  const updateTrigger = (index: number, patch: Partial<TriggerForm>) => {
    setTriggers((prev) => prev.map((trigger, i) => (i === index ? { ...trigger, ...patch } : trigger)));
  };

  const moveStep = (index: number, delta: number) => {
    const target = index + delta;
    if (target < 0 || target >= steps.length) {
      return;
    }
    setSteps((prev) => {
      const next = [...prev];
      const [item] = next.splice(index, 1);
      next.splice(target, 0, item);
      return next;
    });
  };

  const versionColumns: TableColumnsType<WorkflowVersionView> = [
    { title: '版本', dataIndex: 'version', width: 80, render: (value: number) => `v${value}` },
    {
      title: '状态',
      dataIndex: 'status',
      width: 110,
      render: (value: string) => (
        <Tag color={value === 'published' ? 'green' : value === 'draft' ? 'blue' : 'default'}>
          {value === 'published' ? '已发布' : value === 'draft' ? '草稿' : '已废弃'}
        </Tag>
      ),
    },
    { title: '变更说明', dataIndex: 'changelog', render: (value: string | null) => value ?? '—' },
    {
      title: '发布时间',
      dataIndex: 'publishedAt',
      width: 170,
      render: (value: string | null) => formatDateTime(value),
    },
    {
      title: '操作',
      key: 'actions',
      width: 90,
      render: (_value, record) => (
        <Button
          size="small"
          type="link"
          disabled={record.version === currentVersion.version}
          onClick={() => setSelectedVersion(record.version)}
        >
          {record.version === currentVersion.version ? '当前' : '查看'}
        </Button>
      ),
    },
  ];

  const webhookBase = `/api/v1/webhooks/tenants/${meQuery.data?.tenantCode ?? '<tenantCode>'}/workflows/${workflow.key}/triggers/`;

  return (
    <div>
      <PageHeader
        title={`${workflow.name}`}
        description={
          <Space wrap>
            <Tag color={workflow.status === 'active' ? 'green' : 'default'}>
              {workflow.status === 'active' ? '启用' : '已归档'}
            </Tag>
            <span className="muted">key: {workflow.key}</span>
            {workflow.publishedVersion != null ? (
              <Tag color="green">已发布 v{workflow.publishedVersion}</Tag>
            ) : (
              <Tag color="orange">未发布</Tag>
            )}
            <span className="muted">当前查看 v{currentVersion.version}</span>
          </Space>
        }
        actions={
          <Space wrap>
            <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/workflows')}>
              返回列表
            </Button>
            <Select
              style={{ width: 170 }}
              value={currentVersion.version}
              onChange={(value) => setSelectedVersion(value)}
              options={versions.map((version) => ({
                value: version.version,
                label: `v${version.version} · ${version.status === 'published' ? '已发布' : version.status === 'draft' ? '草稿' : '已废弃'}`,
              }))}
            />
            <Button icon={<ReloadOutlined />} onClick={() => void workflowQuery.refetch()} />
            <Button onClick={() => navigate(`/workflows/runs?workflowId=${workflow.id}`)}>
              查看运行
            </Button>
            <Button icon={<PlusOutlined />} loading={createVersion.isPending} onClick={() => void handleNewDraft()}>
              新建草稿版本
            </Button>
          </Space>
        }
      />

      {actionError ? (
        <Alert type="error" showIcon message={actionError} style={{ marginBottom: 16 }} closable onClose={() => setActionError(null)} />
      ) : null}
      {validation ? <IssuesAlert validation={validation} /> : null}
      {!editable ? (
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 16 }}
          message="已发布/已废弃版本不可修改"
          description="草稿可编辑，发布后版本快照不可变；如需调整请点击“新建草稿版本”，修改并发布新版本。"
        />
      ) : null}

      <Card className="panel" style={{ marginBottom: 16 }}>
        <Typography.Title level={5} style={{ marginTop: 0 }}>
          基本信息
        </Typography.Title>
        <Form form={metaForm} layout="vertical">
          <Space align="start" wrap style={{ width: '100%' }}>
            <Form.Item name="name" label="名称" rules={[{ required: true, message: '请输入名称' }]} style={{ minWidth: 280 }}>
              <Input maxLength={128} />
            </Form.Item>
            <Form.Item name="description" label="描述" style={{ minWidth: 420 }}>
              <Input maxLength={500} placeholder="流程用途与边界说明" />
            </Form.Item>
            <Form.Item label=" ">
              <Button loading={updateWorkflow.isPending} onClick={() => void handleSaveMeta()}>
                保存基本信息
              </Button>
            </Form.Item>
          </Space>
        </Form>
      </Card>

      <Card
        className="panel"
        style={{ marginBottom: 16 }}
        title="触发器"
        extra={
          <Space>
            {editable ? (
              <Button size="small" icon={<PlusOutlined />} onClick={() => setTriggers((prev) => [...prev, newTrigger(prev)])}>
                添加触发器
              </Button>
            ) : null}
          </Space>
        }
      >
        {triggers.length === 0 ? <span className="muted">未配置触发器</span> : null}
        <Space direction="vertical" style={{ width: '100%' }} size={12}>
          {triggers.map((trigger, index) => (
            <Card key={`${trigger.key}-${index}`} size="small" type="inner" title={`触发器 ${index + 1}`}>
              <Space wrap align="start">
                <div>
                  <div className="muted">Key</div>
                  <Input
                    style={{ width: 170 }}
                    value={trigger.key}
                    disabled={!editable}
                    onChange={(event) => updateTrigger(index, { key: event.target.value })}
                  />
                </div>
                <div>
                  <div className="muted">类型</div>
                  <Select
                    style={{ width: 190 }}
                    value={trigger.type}
                    disabled={!editable}
                    onChange={(value) => updateTrigger(index, { type: value as TriggerType })}
                    options={(Object.keys(TRIGGER_TYPE_LABELS) as TriggerType[]).map((type) => ({
                      value: type,
                      label: TRIGGER_TYPE_LABELS[type],
                    }))}
                  />
                </div>
                {trigger.type === 'webhook' ? (
                  <div>
                    <div className="muted">签名密钥（写入后只显示掩码）</div>
                    <Input.Password
                      style={{ width: 300 }}
                      placeholder={trigger.secretMasked ? `已配置 ${trigger.secretMasked}，留空沿用` : '至少 16 位'}
                      value={trigger.secret}
                      disabled={!editable}
                      onChange={(event) => updateTrigger(index, { secret: event.target.value })}
                    />
                    <div className="muted" style={{ marginTop: 4 }}>
                      URL：<code>{webhookBase}{trigger.key}</code>
                    </div>
                    <div className="muted">
                      请求头 X-Forge-Timestamp 与 X-Forge-Signature: sha256=HMAC(secret, timestamp + &quot;.&quot; + body)
                    </div>
                  </div>
                ) : null}
                {trigger.type === 'schedule' ? (
                  <>
                    <div>
                      <div className="muted">频率</div>
                      <Select
                        style={{ width: 120 }}
                        value={trigger.frequency}
                        disabled={!editable}
                        onChange={(value) => updateTrigger(index, { frequency: value as 'daily' | 'weekly' })}
                        options={[
                          { value: 'daily', label: '每日' },
                          { value: 'weekly', label: '每周' },
                        ]}
                      />
                    </div>
                    {trigger.frequency === 'weekly' ? (
                      <div>
                        <div className="muted">星期</div>
                        <Select
                          style={{ width: 110 }}
                          value={trigger.dayOfWeek}
                          disabled={!editable}
                          onChange={(value) => updateTrigger(index, { dayOfWeek: value })}
                          options={[1, 2, 3, 4, 5, 6, 7].map((day) => ({
                            value: day,
                            label: `周${['一', '二', '三', '四', '五', '六', '日'][day - 1]}`,
                          }))}
                        />
                      </div>
                    ) : null}
                    <div>
                      <div className="muted">小时（0-23）</div>
                      <InputNumber
                        min={0}
                        max={23}
                        value={trigger.hourOfDay}
                        disabled={!editable}
                        onChange={(value) => updateTrigger(index, { hourOfDay: value ?? 9 })}
                      />
                    </div>
                    <div>
                      <div className="muted">时区</div>
                      <Input
                        style={{ width: 160 }}
                        value={trigger.timezone}
                        disabled={!editable}
                        onChange={(event) => updateTrigger(index, { timezone: event.target.value })}
                      />
                    </div>
                  </>
                ) : null}
                {trigger.type === 'channel' ? (
                  <>
                    <div>
                      <div className="muted">渠道</div>
                      <Select
                        style={{ width: 120 }}
                        value={trigger.channel}
                        disabled={!editable}
                        onChange={(value) => updateTrigger(index, { channel: value as 'any' | 'feishu' | 'wecom' })}
                        options={[
                          { value: 'any', label: '任意渠道' },
                          { value: 'feishu', label: '飞书' },
                          { value: 'wecom', label: '企业微信' },
                        ]}
                      />
                    </div>
                    <div>
                      <div className="muted">事件类型</div>
                      <Input
                        style={{ width: 190 }}
                        value={trigger.eventType}
                        disabled={!editable}
                        placeholder="ticket.created / message.received"
                        onChange={(event) => updateTrigger(index, { eventType: event.target.value })}
                      />
                    </div>
                  </>
                ) : null}
                {editable ? (
                  <div>
                    <div className="muted">&nbsp;</div>
                    <Button
                      danger
                      icon={<DeleteOutlined />}
                      onClick={() => setTriggers((prev) => prev.filter((_, i) => i !== index))}
                    />
                  </div>
                ) : null}
              </Space>
            </Card>
          ))}
        </Space>
      </Card>

      <Card
        className="panel"
        style={{ marginBottom: 16 }}
        title={`步骤编排（${steps.length}）`}
        extra={
          editable ? (
            <Space wrap>
              {(Object.keys(STEP_TYPE_LABELS) as StepType[]).map((type) => (
                <Button
                  key={type}
                  size="small"
                  icon={<PlusOutlined />}
                  onClick={() => setSteps((prev) => [...prev, newStep(type, prev)])}
                >
                  {STEP_TYPE_LABELS[type]}
                </Button>
              ))}
            </Space>
          ) : null
        }
      >
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 12 }}
          message="模板变量"
          description={
            <span>
              可用 <code>{'{{input.字段}}'}</code>、<code>{'{{steps.s1.text}}'}</code>、
              <code>{'{{steps.s1.data.字段}}'}</code>、<code>{'{{steps.s1.childRunId}}'}</code>、
              <code>{'{{variables.字段}}'}</code>；步骤按顺序执行，<code>next</code> 可显式跳转，条件分支使用 then/else。
              高风险 MCP 工具仍由运行时策略强制审批。
            </span>
          }
        />
        <div style={{ marginBottom: 12 }}>
          <div className="muted">流程变量（JSON）</div>
          <Input.TextArea
            rows={2}
            value={variablesText}
            disabled={!editable}
            onChange={(event) => setVariablesText(event.target.value)}
          />
        </div>
        {steps.length === 0 ? <Alert type="warning" showIcon message="至少添加一个步骤" /> : null}
        <Space direction="vertical" style={{ width: '100%' }} size={12}>
          {steps.map((step, index) => (
            <Card
              key={`${step.id}-${index}`}
              size="small"
              type="inner"
              title={`步骤 ${index + 1} · ${STEP_TYPE_LABELS[step.type]}`}
              extra={
                editable ? (
                  <Space>
                    <Button size="small" icon={<ArrowUpOutlined />} disabled={index === 0} onClick={() => moveStep(index, -1)} />
                    <Button size="small" icon={<ArrowDownOutlined />} disabled={index === steps.length - 1} onClick={() => moveStep(index, 1)} />
                    <Button
                      size="small"
                      danger
                      icon={<DeleteOutlined />}
                      onClick={() => setSteps((prev) => prev.filter((_, i) => i !== index))}
                    />
                  </Space>
                ) : null
              }
            >
              <Space wrap align="start">
                <div>
                  <div className="muted">步骤 ID</div>
                  <Input
                    style={{ width: 130 }}
                    value={step.id}
                    disabled={!editable}
                    onChange={(event) => updateStep(index, { id: event.target.value })}
                  />
                </div>
                <div>
                  <div className="muted">名称</div>
                  <Input
                    style={{ width: 170 }}
                    value={step.name}
                    disabled={!editable}
                    onChange={(event) => updateStep(index, { name: event.target.value })}
                  />
                </div>
                <div>
                  <div className="muted">类型</div>
                  <Select
                    style={{ width: 170 }}
                    value={step.type}
                    disabled={!editable}
                    onChange={(value) => updateStep(index, { type: value as StepType })}
                    options={(Object.keys(STEP_TYPE_LABELS) as StepType[]).map((type) => ({
                      value: type,
                      label: STEP_TYPE_LABELS[type],
                    }))}
                  />
                </div>
                {step.type !== 'condition' ? (
                  <div>
                    <div className="muted">下一步（可选）</div>
                    <Select
                      allowClear
                      style={{ width: 190 }}
                      value={step.next || undefined}
                      disabled={!editable}
                      placeholder="默认下一步"
                      onChange={(value) => updateStep(index, { next: value ?? '' })}
                      options={stepOptions.filter((option) => option.value !== step.id)}
                    />
                  </div>
                ) : null}
              </Space>

              <Divider style={{ margin: '12px 0' }} />

              {step.type === 'mcp_tool' ? (
                <>
                  <Space wrap align="start">
                    <div>
                      <div className="muted">工具引用 toolRef</div>
                      <Input
                        style={{ width: 280 }}
                        placeholder="mcp.serverKey.toolName"
                        value={step.toolRef}
                        disabled={!editable}
                        onChange={(event) => updateStep(index, { toolRef: event.target.value })}
                      />
                    </div>
                    <div>
                      <div className="muted">超时（秒）</div>
                      <InputNumber
                        min={1}
                        max={120}
                        value={step.timeoutSeconds}
                        disabled={!editable}
                        onChange={(value) => updateStep(index, { timeoutSeconds: value ?? 30 })}
                      />
                    </div>
                    <div>
                      <div className="muted">重试次数</div>
                      <InputNumber
                        min={0}
                        max={5}
                        value={step.retries}
                        disabled={!editable}
                        onChange={(value) => updateStep(index, { retries: value ?? 0 })}
                      />
                    </div>
                    <div>
                      <div className="muted">失败处理</div>
                      <Select
                        style={{ width: 130 }}
                        value={step.onError}
                        disabled={!editable}
                        onChange={(value) => updateStep(index, { onError: value as 'fail' | 'continue' })}
                        options={[
                          { value: 'fail', label: '失败并补偿' },
                          { value: 'continue', label: '记录后继续' },
                        ]}
                      />
                    </div>
                  </Space>
                  <div style={{ marginTop: 10 }}>
                    <div className="muted">arguments（JSON，支持模板）</div>
                    <Input.TextArea
                      rows={3}
                      value={step.argumentsText}
                      disabled={!editable}
                      onChange={(event) => updateStep(index, { argumentsText: event.target.value })}
                    />
                  </div>
                  <Divider dashed style={{ margin: '10px 0' }} />
                  <Space wrap align="start">
                    <div>
                      <div className="muted">失败补偿工具 toolRef（可选）</div>
                      <Input
                        style={{ width: 280 }}
                        placeholder="mcp.serverKey.compensateTool"
                        value={step.compensationToolRef}
                        disabled={!editable}
                        onChange={(event) => updateStep(index, { compensationToolRef: event.target.value })}
                      />
                    </div>
                    <div>
                      <div className="muted">补偿参数（JSON）</div>
                      <Input.TextArea
                        rows={2}
                        style={{ width: 360 }}
                        value={step.compensationArgumentsText}
                        disabled={!editable}
                        onChange={(event) => updateStep(index, { compensationArgumentsText: event.target.value })}
                      />
                    </div>
                  </Space>
                </>
              ) : null}

              {step.type === 'agent' || step.type === 'team' ? (
                <>
                  <Space wrap align="start">
                    <div>
                      <div className="muted">{step.type === 'agent' ? 'Agent' : '团队'}</div>
                      <AutoComplete
                        style={{ width: 320 }}
                        placeholder="选择或输入 UUID"
                        value={step.targetId}
                        disabled={!editable}
                        options={step.type === 'agent' ? agentOptions : teamOptions}
                        onChange={(value) => updateStep(index, { targetId: value })}
                        filterOption={(input, option) =>
                          String(option?.label ?? '').toLowerCase().includes(input.toLowerCase())
                        }
                      />
                    </div>
                    <div>
                      <div className="muted">超时（秒）</div>
                      <InputNumber
                        min={5}
                        max={3600}
                        value={step.timeoutSeconds}
                        disabled={!editable}
                        onChange={(value) => updateStep(index, { timeoutSeconds: value ?? 300 })}
                      />
                    </div>
                    <div>
                      <div className="muted">重试次数</div>
                      <InputNumber
                        min={0}
                        max={3}
                        value={step.retries}
                        disabled={!editable}
                        onChange={(value) => updateStep(index, { retries: value ?? 0 })}
                      />
                    </div>
                    <div>
                      <div className="muted">失败处理</div>
                      <Select
                        style={{ width: 130 }}
                        value={step.onError}
                        disabled={!editable}
                        onChange={(value) => updateStep(index, { onError: value as 'fail' | 'continue' })}
                        options={[
                          { value: 'fail', label: '失败并补偿' },
                          { value: 'continue', label: '记录后继续' },
                        ]}
                      />
                    </div>
                  </Space>
                  <div style={{ marginTop: 10 }}>
                    <div className="muted">运行目标 goal（支持模板）</div>
                    <Input.TextArea
                      rows={2}
                      value={step.goal}
                      disabled={!editable}
                      onChange={(event) => updateStep(index, { goal: event.target.value })}
                    />
                  </div>
                </>
              ) : null}

              {step.type === 'approval' ? (
                <>
                  <Space wrap align="start">
                    <div>
                      <div className="muted">审批标题</div>
                      <Input
                        style={{ width: 280 }}
                        value={step.title}
                        disabled={!editable}
                        onChange={(event) => updateStep(index, { title: event.target.value })}
                      />
                    </div>
                    <div>
                      <div className="muted">所需通过人数</div>
                      <InputNumber
                        min={1}
                        max={3}
                        value={step.requiredApprovals}
                        disabled={!editable}
                        onChange={(value) => updateStep(index, { requiredApprovals: value ?? 1 })}
                      />
                    </div>
                    <div>
                      <div className="muted">过期秒数</div>
                      <InputNumber
                        min={60}
                        max={86400}
                        value={step.expiresInSeconds}
                        disabled={!editable}
                        onChange={(value) => updateStep(index, { expiresInSeconds: value ?? 1800 })}
                      />
                    </div>
                    <div>
                      <div className="muted">审批角色（逗号分隔，留空=任意审批角色）</div>
                      <Input
                        style={{ width: 280 }}
                        placeholder="tenant_admin,approver"
                        value={step.approverRolesText}
                        disabled={!editable}
                        onChange={(event) => updateStep(index, { approverRolesText: event.target.value })}
                      />
                    </div>
                  </Space>
                  <div style={{ marginTop: 10 }}>
                    <div className="muted">审批说明（支持模板）</div>
                    <Input.TextArea
                      rows={2}
                      value={step.description}
                      disabled={!editable}
                      onChange={(event) => updateStep(index, { description: event.target.value })}
                    />
                  </div>
                </>
              ) : null}

              {step.type === 'condition' ? (
                <Space wrap align="start">
                  <div>
                    <div className="muted">条件表达式</div>
                    <Input
                      style={{ width: 420 }}
                      placeholder='{{steps.s1.data.echo}} == "high"'
                      value={step.expression}
                      disabled={!editable}
                      onChange={(event) => updateStep(index, { expression: event.target.value })}
                    />
                  </div>
                  <div>
                    <div className="muted">为真跳转 then</div>
                    <Select
                      style={{ width: 190 }}
                      value={step.then || undefined}
                      disabled={!editable}
                      onChange={(value) => updateStep(index, { then: value })}
                      options={stepOptions.filter((option) => option.value !== step.id)}
                    />
                  </div>
                  <div>
                    <div className="muted">为假跳转 else</div>
                    <Select
                      style={{ width: 190 }}
                      value={step.else || undefined}
                      disabled={!editable}
                      onChange={(value) => updateStep(index, { else: value })}
                      options={stepOptions.filter((option) => option.value !== step.id)}
                    />
                  </div>
                </Space>
              ) : null}

              {step.type === 'wait' ? (
                <Space wrap align="start">
                  <div>
                    <div className="muted">等待秒数（1-300）</div>
                    <InputNumber
                      min={1}
                      max={300}
                      value={step.seconds}
                      disabled={!editable}
                      onChange={(value) => updateStep(index, { seconds: value ?? 1 })}
                    />
                  </div>
                  <div>
                    <div className="muted">失败处理</div>
                    <Select
                      style={{ width: 130 }}
                      value={step.onError}
                      disabled={!editable}
                      onChange={(value) => updateStep(index, { onError: value as 'fail' | 'continue' })}
                      options={[
                        { value: 'fail', label: '失败并补偿' },
                        { value: 'continue', label: '记录后继续' },
                      ]}
                    />
                  </div>
                </Space>
              ) : null}
            </Card>
          ))}
        </Space>
      </Card>

      {editable ? (
        <Card className="panel" style={{ marginBottom: 16 }}>
          <Space wrap>
            <Button icon={<SaveOutlined />} loading={updateVersion.isPending} onClick={() => void saveDraft().then((saved) => { if (saved) message.success('草稿已保存'); })}>
              保存草稿
            </Button>
            <Button loading={validateVersion.isPending} onClick={() => void handleValidate()}>
              保存并校验
            </Button>
            <Button type="primary" icon={<RocketOutlined />} loading={publishVersion.isPending} onClick={() => void handlePublish()}>
              发布当前版本
            </Button>
          </Space>
        </Card>
      ) : (
        <Card className="panel" style={{ marginBottom: 16 }}>
          <Space wrap>
            <Button icon={<PlusOutlined />} loading={createVersion.isPending} onClick={() => void handleNewDraft()}>
              基于已发布版本创建新草稿
            </Button>
            {workflow.publishedVersion != null ? (
              <Button type="primary" icon={<PlayCircleOutlined />} onClick={() => setRunOpen(true)}>
                手动运行已发布版本
              </Button>
            ) : null}
          </Space>
        </Card>
      )}

      <Card className="panel" title="版本历史">
        <Table<WorkflowVersionView>
          rowKey="id"
          size="small"
          pagination={false}
          columns={versionColumns}
          dataSource={versions}
        />
      </Card>

      <Modal
        title="手动触发流程"
        open={runOpen}
        width={620}
        onCancel={() => setRunOpen(false)}
        onOk={() => void submitRun()}
        confirmLoading={triggerWorkflow.isPending}
        okText="入队执行"
      >
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 12 }}
          message={`将使用已发布版本 v${workflow.publishedVersion ?? '—'} 的快照执行`}
        />
        <div className="muted" style={{ marginBottom: 4 }}>
          触发输入 input（JSON，可在步骤中通过 {'{{input.字段}}'} 引用）
        </div>
        <Input.TextArea rows={6} value={runInputText} onChange={(event) => setRunInputText(event.target.value)} />
        <div className="muted" style={{ margin: '12px 0 4px' }}>
          幂等键（可选；相同幂等键重复触发返回同一次运行）
        </div>
        <Input
          value={runIdempotencyKey}
          onChange={(event) => setRunIdempotencyKey(event.target.value)}
          placeholder="例如 manual-2026-001"
          maxLength={200}
        />
      </Modal>
    </div>
  );
}
