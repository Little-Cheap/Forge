export interface MeResponse {
  tenantId: string;
  tenantCode: string;
  tenantName: string;
  userId: string;
  displayName: string | null;
  email: string | null;
  roles: string[];
  scopes: string[];
  env: string;
  authMode: string;
  authMethod: string | null;
}

export interface AuthConfigView {
  env: string;
  mode: string;
  localLoginEnabled: boolean;
  oidcEnabled: boolean;
  oidcDisplayName: string;
  defaultTenantCode: string;
}

export interface LocalLoginRequest {
  tenantCode: string;
  email: string;
  password: string;
}

export interface TenantView {
  id: string;
  code: string;
  name: string;
  status: string;
  isolationLevel: string;
  region: string;
  plan: string;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface UpdateTenantRequest {
  name?: string;
  status?: 'active' | 'suspended';
}

export interface FeatureFlagView {
  key: string;
  enabled: boolean;
  config: unknown;
  updatedAt: string | null;
}

export interface UpsertFeatureFlagRequest {
  enabled: boolean;
  config: Record<string, unknown>;
}

export interface AuditLogView {
  id: string;
  seq: number;
  occurredAt: string;
  actorType: string;
  actorId: string;
  actorName: string | null;
  onBehalfOf: string | null;
  action: string;
  resourceType: string;
  resourceId: string | null;
  result: string;
  reason: string | null;
  ip: string | null;
  userAgent: string | null;
  requestId: string | null;
  traceId: string | null;
  detail: Record<string, unknown> | null;
  prevHash: string | null;
  hash: string | null;
}

export interface PageResponse<T> {
  items: T[];
  nextPageToken: string | null;
  total: number | null;
}

export interface AuditLogQuery {
  action?: string;
  actorId?: string;
  resourceType?: string;
  from?: string;
  to?: string;
  pageSize?: number;
  pageToken?: string;
}

export interface ChannelHealth {
  status: string;
  service: string;
  env: string;
  adapters: string[];
  checks: Record<string, string>;
}

export interface ChannelAppView {
  accountKey: string;
  name: string;
  appId: string | null;
  status: 'not_configured' | 'incomplete' | 'ready' | 'disabled' | 'error';
  configured: boolean;
  enabled: boolean;
  appSecretConfigured: boolean;
  encryptKeyConfigured: boolean;
  verificationTokenConfigured: boolean;
  appSecretMasked: string | null;
  encryptKeyMasked: string | null;
  verificationTokenMasked: string | null;
  callbackUrl: string;
  publicBaseUrl: string | null;
  encryptionKeyReady: boolean;
  autoBind: boolean;
  unboundPolicy: 'guide' | 'public_only' | 'open';
  groupAuthRequired: boolean;
  allowedGroupIds: string[];
  agentKey: string;
  lastEventAt: string | null;
  lastVerifiedAt: string | null;
  lastError: string | null;
  updatedAt: string | null;
}

export interface SaveChannelAppRequest {
  name?: string;
  appId: string;
  appSecret?: string;
  encryptKey?: string;
  verificationToken?: string;
  publicBaseUrl?: string;
  autoBind?: boolean;
  unboundPolicy?: 'guide' | 'public_only' | 'open';
  groupAuthRequired?: boolean;
  allowedGroupIds?: string[];
  agentKey?: string;
}

export interface ChannelStatusCheck {
  key: string;
  label: string;
  status: 'pass' | 'fail' | 'unknown';
  detail: string;
}

export interface ChannelStatusView {
  status: string;
  configured: boolean;
  enabled: boolean;
  callbackUrl: string;
  lastEventAt: string | null;
  lastVerifiedAt: string | null;
  lastError: string | null;
  checks: ChannelStatusCheck[];
}

export interface ChannelTestSendRequest {
  openId?: string;
  chatId?: string;
  text?: string;
}

export interface ChannelTestSendResult {
  sent: boolean;
  receiveIdType: string;
  providerMessageId: string | null;
  latencyMs: number;
  code: string | null;
  detail: string | null;
  sentAt: string;
}

export interface WeComAppView {
  accountKey: string;
  name: string;
  corpId: string | null;
  agentId: number | null;
  status: 'not_configured' | 'incomplete' | 'ready' | 'disabled' | 'error';
  configured: boolean;
  enabled: boolean;
  secretConfigured: boolean;
  tokenConfigured: boolean;
  encodingAesKeyConfigured: boolean;
  secretMasked: string | null;
  tokenMasked: string | null;
  encodingAesKeyMasked: string | null;
  callbackUrl: string;
  publicBaseUrl: string | null;
  encryptionKeyReady: boolean;
  autoBind: boolean;
  unboundPolicy: 'guide' | 'public_only' | 'open';
  groupAuthRequired: boolean;
  allowedGroupIds: string[];
  agentKey: string;
  botName: string;
  welcomeText: string | null;
  lastEventAt: string | null;
  lastVerifiedAt: string | null;
  lastError: string | null;
  updatedAt: string | null;
}

export interface SaveWeComAppRequest {
  name?: string;
  corpId: string;
  agentId: number;
  secret?: string;
  token?: string;
  encodingAesKey?: string;
  publicBaseUrl?: string;
  autoBind?: boolean;
  unboundPolicy?: 'guide' | 'public_only' | 'open';
  groupAuthRequired?: boolean;
  allowedGroupIds?: string[];
  agentKey?: string;
  botName?: string;
  welcomeText?: string;
}

export interface WeComTestSendRequest {
  toUser?: string;
  chatId?: string;
  format?: 'text' | 'markdown' | 'template_card';
  text?: string;
}

export interface ApiFieldError {
  field?: string;
  message?: string;
}

export interface KnowledgeBaseView {
  id: string;
  key: string;
  name: string;
  description: string | null;
  visibility: 'tenant' | 'admins';
  status: string;
  docCount: number;
  chunkCount: number;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface CreateKnowledgeBaseRequest {
  name: string;
  description?: string;
  visibility?: 'tenant' | 'admins';
}

export interface DocumentView {
  id: string;
  kbId: string;
  title: string;
  sourceType: string;
  sourceUri: string | null;
  version: number;
  status: 'pending' | 'parsing' | 'ready' | 'partial_failed' | 'failed' | 'offline';
  chunkCount: number;
  tokenCount: number;
  contentLength: number;
  error: string | null;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface ChunkView {
  id: string;
  seq: number;
  content: string;
  tokenCount: number;
}

export interface DocumentDetailView {
  document: DocumentView;
  chunks: ChunkView[];
}

export interface RetrievalHit {
  index: number;
  chunkId: string;
  documentId: string;
  documentTitle: string;
  kbId: string;
  kbName: string;
  seq: number;
  content: string;
  score: number;
}

export interface RetrievalResponse {
  query: string;
  hits: RetrievalHit[];
  topScore: number;
}

export interface AskSessionView {
  id: string;
  title: string;
  channel: string;
  status: string;
  mode: 'ai' | 'collab' | 'human';
  ticketId: string | null;
  messageCount: number;
  lastActiveAt: string | null;
  createdAt: string | null;
}

export interface CitationView {
  index: number;
  chunkId: string;
  documentId: string;
  documentTitle: string;
  kbId: string;
  kbName: string;
  seq: number;
  snippet: string;
  score: number;
}

export interface AskMessageView {
  id: string;
  sessionId: string;
  role: 'user' | 'assistant';
  content: string;
  citations: CitationView[];
  confidence: 'high' | 'medium' | 'low' | null;
  status: string;
  model: string | null;
  mock: boolean;
  feedback: 'positive' | 'negative' | null;
  feedbackReason: string | null;
  feedbackComment: string | null;
  latencyMs: number | null;
  createdAt: string | null;
}

export interface AskAnswer {
  messageId: string;
  sessionId: string;
  answer: string;
  citations: CitationView[];
  confidence: 'high' | 'medium' | 'low';
  fallback: boolean;
  mock: boolean;
  model: string;
  latencyMs: number;
  usage: { inputTokens: number; outputTokens: number; estimated: boolean };
}

export interface GatewayStatus {
  provider: string;
  mock: boolean;
  note: string;
}

export type FeedbackRating = 'positive' | 'negative';
export type FeedbackReason = 'inaccurate' | 'incomplete' | 'outdated' | 'irrelevant';

export interface FeedbackRequest {
  rating: FeedbackRating;
  reason?: FeedbackReason;
  comment?: string;
}

export type TicketType = 'consult' | 'incident' | 'complaint' | 'request' | 'other';
export type TicketPriority = 'P0' | 'P1' | 'P2' | 'P3';
export type TicketStatus =
  | 'pending'
  | 'in_progress'
  | 'pending_approval'
  | 'pending_confirm'
  | 'resolved'
  | 'closed'
  | 'transferred';
export type TicketSource = 'web_ask' | 'feishu_dm' | 'feishu_group' | 'manual';
export type TicketQueue = 'mine' | 'unassigned' | 'overdue' | 'all';

export interface TicketView {
  id: string;
  ticketNo: string;
  title: string;
  description: string | null;
  type: TicketType;
  priority: TicketPriority;
  status: TicketStatus;
  source: TicketSource;
  requesterId: string;
  requesterName: string;
  contact: string | null;
  assigneeId: string | null;
  assigneeName: string | null;
  groupName: string | null;
  sessionId: string | null;
  tags: string[];
  firstResponseDueAt: string | null;
  resolveDueAt: string | null;
  firstRespondedAt: string | null;
  resolvedAt: string | null;
  closedAt: string | null;
  reopenCount: number;
  knowledgeGap: boolean;
  firstResponseRemainingSeconds: number | null;
  resolveRemainingSeconds: number | null;
  firstResponseBreached: boolean;
  resolveBreached: boolean;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface TicketCommentView {
  id: string;
  ticketId: string;
  authorId: string;
  authorName: string;
  visibility: 'public' | 'internal';
  body: string;
  createdAt: string | null;
}

export interface TicketEventView {
  id: string;
  ticketId: string;
  type: string;
  actorId: string | null;
  actorName: string | null;
  fromStatus: TicketStatus | null;
  toStatus: TicketStatus | null;
  detail: Record<string, unknown>;
  createdAt: string | null;
}

export interface TicketDetailView {
  ticket: TicketView;
  sessionContext: {
    sessionId?: string;
    title?: string;
    channel?: string;
    question?: string;
    answer?: string;
    citations?: CitationView[];
    messages?: Array<{ role: string; content: string; createdAt?: string; citations?: CitationView[] }>;
    capturedAt?: string;
  };
  comments: TicketCommentView[];
  events: TicketEventView[];
}

export interface TicketStats {
  pending: number;
  overdue: number;
  resolvedToday: number;
  avgFirstResponseMinutes: number | null;
  total: number;
}

export interface MemberView {
  id: string;
  displayName: string;
  email: string | null;
  status: string;
}

export interface TicketQuery {
  queue?: TicketQueue;
  status?: TicketStatus | '';
  priority?: TicketPriority | '';
  type?: TicketType | '';
  source?: TicketSource | '';
  assigneeId?: string;
  sort?: 'sla' | 'updated';
  pageSize?: number;
  pageToken?: string;
}

export interface CreateTicketRequest {
  sessionId?: string;
  title?: string;
  type?: TicketType;
  priority?: TicketPriority;
  description?: string;
  contact?: string;
  tags?: string[];
}

export interface AssignTicketRequest {
  assigneeId: string | null;
  groupName?: string;
  note?: string;
}

export interface TransitionTicketRequest {
  status: TicketStatus;
  note?: string;
}

export interface CreateTicketCommentRequest {
  body: string;
  visibility?: 'public' | 'internal';
}

// ---------- P2 质量看板 ----------

export interface QualityOverview {
  sessionCount: number;
  messageCount: number;
  userMessageCount: number;
  assistantMessageCount: number;
  fallbackAnswers: number;
  fallbackRate: number | null;
  positiveFeedback: number;
  negativeFeedback: number;
  positiveRate: number | null;
  transferredSessions: number;
  transferRate: number | null;
  ticketCount: number;
  resolvedTickets: number;
  firstResolvedTickets: number;
  firstResolveRate: number | null;
  firstResponseP50Seconds: number | null;
  resolutionP50Seconds: number | null;
  firstResponseSlaMet: number;
  firstResponseSlaEligible: number;
  firstResponseSlaRate: number | null;
  resolveSlaMet: number;
  resolveSlaEligible: number;
  resolveSlaRate: number | null;
  p50LatencyMs: number | null;
}

export interface QualityBucket {
  key: string;
  count: number;
}

export interface QualityChannelBucket {
  channel: string;
  sessions: number;
  messages: number;
  fallbackAnswers: number;
  fallbackRate: number | null;
  positive: number;
  negative: number;
  positiveRate: number | null;
  tickets: number;
}

export interface QualityTrendPoint {
  date: string;
  sessions: number;
  messages: number;
  fallbackAnswers: number;
  tickets: number;
  resolvedTickets: number;
}

export interface QualityFallbackQuestion {
  question: string;
  count: number;
}

export interface QualityMetrics {
  range: { from: string; to: string; timezone: string };
  overview: QualityOverview;
  ticketByStatus: QualityBucket[];
  ticketBySource: QualityBucket[];
  ticketByPriority: QualityBucket[];
  channelDistribution: QualityChannelBucket[];
  trend: QualityTrendPoint[];
  fallbackQuestions: QualityFallbackQuestion[];
  negativeFeedbackReasons: QualityBucket[];
}

export interface QualityQuery {
  from?: string;
  to?: string;
  channel?: '' | 'web' | 'feishu';
}

// ---------- P2 报表中心 ----------

export type ReportColumnType = 'STRING' | 'NUMBER' | 'PERCENT' | 'DATE' | 'DATETIME' | 'BOOLEAN';

export interface ReportColumn {
  key: string;
  title: string;
  type: ReportColumnType;
}

export interface ReportTemplateView {
  key: string;
  name: string;
  description: string;
  columns: ReportColumn[];
}

export interface ReportResult {
  templateKey: string;
  templateName: string;
  range: { from: string; to: string; timezone: string };
  columns: ReportColumn[];
  rows: Array<Record<string, unknown>>;
  total: number;
  page: number;
  pageSize: number;
  generatedAt: string;
}

export interface ReportQuery {
  templateKey: string;
  from?: string;
  to?: string;
  channel?: string;
  status?: string;
  priority?: string;
  source?: string;
  type?: string;
  page?: number;
  pageSize?: number;
}

export type ReportFrequency = 'daily' | 'weekly';

export interface ReportRecipient {
  type: 'user' | 'chat';
  id: string;
}

export interface ReportScheduleView {
  id: string;
  name: string;
  templateKey: string;
  templateName: string;
  params: Record<string, string>;
  frequency: ReportFrequency;
  dayOfWeek: number | null;
  hourOfDay: number;
  timezone: string;
  recipients: ReportRecipient[];
  enabled: boolean;
  nextRunAt: string | null;
  lastRunAt: string | null;
  lastStatus: string | null;
  lastError: string | null;
  createdBy: string | null;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface ReportScheduleRequest {
  name: string;
  templateKey: string;
  channel?: string;
  status?: string;
  priority?: string;
  source?: string;
  type?: string;
  frequency: ReportFrequency;
  dayOfWeek?: number | null;
  hourOfDay: number;
  timezone?: string;
  recipients: ReportRecipient[];
  enabled: boolean;
}

export interface ReportRunView {
  id: string;
  scheduleId: string | null;
  templateKey: string;
  templateName: string;
  params: Record<string, string>;
  periodStart: string;
  periodEnd: string;
  status: 'pending' | 'running' | 'succeeded' | 'failed';
  attempt: number;
  maxAttempts: number;
  nextRetryAt: string | null;
  rowCount: number | null;
  summary: Record<string, unknown>;
  error: string | null;
  startedAt: string | null;
  finishedAt: string | null;
  createdAt: string | null;
}

export interface ReportRunQuery {
  scheduleId?: string;
  status?: string;
  page?: number;
  pageSize?: number;
}

// ---------------------------------------------------------------- P3 应用平台

export interface AppSpecPage {
  key: string;
  type: 'chat' | 'form' | 'ticket' | string;
  title: string;
  config: Record<string, unknown>;
}

export interface AppSpecDocument {
  apiVersion: string;
  kind: string;
  metadata: { key: string; name: string; description?: string | null };
  spec: {
    agentRef?: string;
    knowledgeBaseRef?: string;
    pages: AppSpecPage[];
    permissions: { visibility: 'private' | 'roles' | 'tenant'; roles: string[]; allowAnonymous: boolean };
    triggers: AppTriggerView[];
    resources?: Record<string, unknown>;
    environments?: string[];
  };
}

export interface AppTriggerView {
  type: 'webhook' | 'schedule' | 'channel' | 'event' | string;
  key: string;
  config: Record<string, unknown>;
  enabled: boolean;
}

export interface AppView {
  id: string;
  key: string;
  name: string;
  description: string | null;
  templateKey: string | null;
  status: string;
  ownerId: string;
  latestVersion: number | null;
  latestVersionStatus: string | null;
  deploymentCount: number;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface AppVersionView {
  id: string;
  appId: string;
  version: number;
  status: 'draft' | 'published' | 'deprecated' | string;
  schemaVersion: string;
  spec: AppSpecDocument;
  bundleDigest: string | null;
  changelog: string | null;
  createdBy: string;
  createdAt: string | null;
  publishedAt: string | null;
  triggers: AppTriggerView[];
}

export interface AppDeploymentView {
  id: string;
  appId: string;
  appVersionId: string;
  version: number;
  environment: 'dev' | 'staging' | 'prod' | string;
  driver: string;
  status: 'pending' | 'deploying' | 'active' | 'rendered' | 'failed' | 'superseded' | 'rolled_back' | string;
  unitRef: string | null;
  accessUrl: string | null;
  health: Record<string, unknown>;
  runtime: Record<string, unknown>;
  failureReason: string | null;
  previousId: string | null;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface AppRouteView {
  id: string;
  appId: string;
  deploymentId: string;
  environment: string;
  path: string;
  accessUrl: string;
  status: string;
  updatedAt: string | null;
}

export interface AppAccessPolicyView {
  appId: string;
  visibility: 'private' | 'roles' | 'tenant' | string;
  roles: string[];
  allowAnonymous: boolean;
  updatedBy: string | null;
  updatedAt: string | null;
}

export interface AppDetailView {
  app: AppView;
  versions: AppVersionView[];
  deployments: AppDeploymentView[];
  routes: AppRouteView[];
  triggers: AppTriggerView[];
  accessPolicy: AppAccessPolicyView;
}

export interface AppTemplateView {
  key: string;
  name: string;
  description: string;
  pageType: string;
  capabilities: string[];
  defaultTriggers: AppTriggerView[];
  defaultSpec: AppSpecDocument;
}

export interface AppIssue {
  level: 'error' | 'warning' | string;
  code: string;
  field: string;
  message: string;
}

export interface AppValidationView {
  valid: boolean;
  issues: AppIssue[];
}

export interface AppPreviewView {
  appKey: string;
  appName: string;
  version: number;
  status: string;
  spec: AppSpecDocument;
  html: string;
  warnings: AppIssue[];
}

export interface CreateAppRequest {
  key: string;
  name: string;
  description?: string;
  templateKey: string;
  agentRef?: string;
  knowledgeBaseRef?: string;
  pageType?: string;
  visibility?: 'private' | 'roles' | 'tenant';
  roles?: string[];
  allowAnonymous?: boolean;
  triggers?: AppTriggerView[];
  changelog?: string;
}

export interface UpdateAppAccessPolicyRequest {
  visibility: 'private' | 'roles' | 'tenant';
  roles: string[];
  allowAnonymous: boolean;
}

export interface DeployAppRequest {
  environment: 'dev' | 'staging' | 'prod';
  version?: number | null;
}

// ---------------------------------------------------------------- P4 多智能体

export interface AgentToolRef {
  ref: string;
  policy?: 'allow' | 'approval' | 'deny';
}

export interface AgentTemplateView {
  key: string;
  name: string;
  description: string;
  defaultKeyPrefix: string;
  modelAlias: string;
  systemPrompt: string;
  tools: string[];
  kbRefs: string[];
  suggestedRole: string;
}

export interface AgentView {
  id: string;
  key: string;
  name: string;
  description: string | null;
  status: string;
  visibility: string;
  templateKey: string | null;
  modelAlias: string;
  currentVersion: number | null;
  currentVersionStatus: string | null;
  ownerId: string | null;
  tools: string[];
  knowledgeBases: string[];
  maxTurns: number | null;
  timeoutSeconds: number | null;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface AgentVersionView {
  id: string;
  agentId: string;
  version: number;
  status: string;
  spec: Record<string, unknown>;
  changelog: string | null;
  createdBy: string | null;
  createdAt: string | null;
  publishedAt: string | null;
}

export interface AgentDetailView {
  agent: AgentView;
  versions: AgentVersionView[];
}

export interface CreateAgentRequest {
  key: string;
  name: string;
  description?: string;
  templateKey?: string;
  modelAlias?: string;
  temperature?: number;
  maxOutputTokens?: number;
  systemPrompt?: string;
  tools?: AgentToolRef[];
  kbRefs?: string[];
  visibility?: 'private' | 'team' | 'tenant';
  roles?: string[];
  maxTurns?: number;
  maxSteps?: number;
  timeoutSeconds?: number;
  maxTokensPerRun?: number;
  changelog?: string;
}

export interface CreateAgentBatchRequest {
  templateKey: string;
  count: number;
  keyPrefix: string;
  namePrefix: string;
  description?: string;
  modelAlias?: string;
}

export interface TeamMemberView {
  agentId: string;
  agentKey: string;
  agentName: string;
  role: string;
  delegation: string;
  maxConcurrency: number;
  agentStatus: string;
  publishedVersion: number | null;
}

export interface TeamView {
  id: string;
  key: string;
  name: string;
  description: string | null;
  topology: 'supervisor' | 'pipeline';
  status: string;
  version: number;
  coordinatorAgentId: string | null;
  coordinatorAgentName: string | null;
  members: TeamMemberView[];
  maxWallClockSeconds: number | null;
  maxTokensPerRun: number | null;
  synthesisStrategy: string | null;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface TeamMemberRequest {
  agentId: string;
  role: string;
  delegation?: 'sync' | 'background';
  maxConcurrency?: number;
}

export interface CreateTeamRequest {
  key: string;
  name: string;
  description?: string;
  topology: 'supervisor' | 'pipeline';
  coordinatorAgentId?: string;
  members: TeamMemberRequest[];
  maxWallClockSeconds?: number;
  maxTokensPerRun?: number;
  synthesisStrategy?: string;
}

export interface RunView {
  id: string;
  sessionId: string;
  teamId: string | null;
  teamName: string | null;
  agentId: string | null;
  agentName: string | null;
  agentVersionId: string;
  mode: string;
  topology: string;
  status: string;
  goal: string;
  output: string | null;
  mock: boolean;
  errorCode: string | null;
  errorMessage: string | null;
  attempt: number;
  tokenIn: number;
  tokenOut: number;
  totalTokens: number;
  turnCount: number;
  stepCount: number;
  createdAt: string | null;
  startedAt: string | null;
  endedAt: string | null;
}

export interface RunTurnView {
  id: string;
  seq: number;
  status: string;
  agentId: string | null;
  agentName: string | null;
  input: string | null;
  output: string | null;
  error: string | null;
  startedAt: string | null;
  endedAt: string | null;
}

export interface RunStepView {
  id: string;
  turnSeq: number;
  seq: number;
  stepKey: string;
  type: string;
  agentId: string | null;
  agentName: string | null;
  status: string;
  attempt: number;
  input: string | null;
  output: string | null;
  error: string | null;
  tokenIn: number;
  tokenOut: number;
  latencyMs: number | null;
  startedAt: string | null;
  endedAt: string | null;
}

export interface RunEventView {
  id: string;
  seq: number;
  type: string;
  payload: Record<string, unknown>;
  createdAt: string | null;
}

export interface RunCheckpointView {
  seq: number;
  stateVersion: number;
  createdAt: string | null;
}

export interface RunDetailView {
  run: RunView;
  turns: RunTurnView[];
  steps: RunStepView[];
  events: RunEventView[];
  checkpoints: RunCheckpointView[];
}

export interface CreateRunRequest {
  teamId?: string;
  agentId?: string;
  goal: string;
  inputs?: Record<string, unknown>;
  toolCalls?: ToolCallRequest[];
}

export interface ToolCallRequest {
  toolRef: string;
  arguments: Record<string, unknown>;
}

export interface McpServerView {
  id: string;
  key: string;
  name: string;
  transport: 'streamable_http' | 'sse';
  endpoint: string;
  authType: 'none' | 'bearer' | 'api_key' | 'oauth2_client_credentials';
  secretRef: string | null;
  secretMasked: string | null;
  authConfig: Record<string, unknown>;
  riskLevel: string;
  status: string;
  allowedHosts: string[];
  limits: Record<string, unknown>;
  health: Record<string, unknown>;
  toolCount: number;
  lastTestedAt: string | null;
  lastError: string | null;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface CreateMcpServerRequest {
  key: string;
  name: string;
  transport: 'streamable_http' | 'sse';
  endpoint: string;
  authType: 'none' | 'bearer' | 'api_key' | 'oauth2_client_credentials';
  secret?: string;
  authConfig?: Record<string, unknown>;
  riskLevel?: string;
  allowedHosts?: string[];
  limits?: Record<string, unknown>;
  discoverOnCreate?: boolean;
}

export interface McpToolView {
  id: string;
  serverId: string;
  serverKey: string;
  name: string;
  fullName: string;
  description: string;
  inputSchema: Record<string, unknown>;
  outputSchema: Record<string, unknown> | null;
  riskLevel: string;
  defaultPolicy: string;
  schemaHash: string;
  schemaWarnings: string[];
  enabled: boolean;
  createdAt: string | null;
}

export interface ToolPolicyView {
  id: string;
  subjectType: string;
  subjectId: string;
  toolRef: string;
  decision: 'allow' | 'approval' | 'deny';
  constraints: Record<string, unknown>;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface UpsertToolPolicyRequest {
  subjectType: 'tenant' | 'agent' | 'team' | 'user' | 'role';
  subjectId?: string;
  toolRef: string;
  decision: 'allow' | 'approval' | 'deny';
  constraints?: Record<string, unknown>;
}

export interface ApprovalDecisionView {
  id: string;
  approvalId: string;
  approverId: string;
  approverName: string | null;
  decision: string;
  comment: string | null;
  createdAt: string | null;
}

export interface ApprovalView {
  id: string;
  runId: string;
  toolRef: string;
  serverKey: string;
  toolName: string;
  riskLevel: string;
  status: string;
  requiredApprovals: number;
  approvedCount: number;
  approverRoles: string[];
  requestedBy: string;
  decidedBy: string | null;
  expiresAt: string;
  decidedAt: string | null;
  comment: string | null;
  argsPreview: Record<string, unknown>;
  decisions: ApprovalDecisionView[];
  canApprove: boolean;
  createdAt: string | null;
  targetType?: 'run' | 'workflow' | string;
}

export interface ToolInvocationView {
  id: string;
  runId: string;
  stepKey: string;
  toolRef: string;
  serverKey: string;
  toolName: string;
  decision: string;
  approvalId: string | null;
  status: string;
  argsDigest: string;
  argsPreview: Record<string, unknown>;
  resultPreview: string | null;
  resultBytes: number | null;
  retryCount: number;
  latencyMs: number | null;
  errorCode: string | null;
  errorMessage: string | null;
  requestedBy: string | null;
  createdAt: string | null;
  finishedAt: string | null;
}

// ---------------------------------------------------------------- P5 跨系统编排

export type WorkflowRunStatus =
  | 'queued'
  | 'running'
  | 'waiting_approval'
  | 'succeeded'
  | 'failed'
  | 'canceled'
  | 'expired';

export interface WorkflowTriggerView {
  key: string;
  type: 'manual' | 'webhook' | 'schedule' | 'channel' | string;
  config: Record<string, unknown>;
  secretMasked: string | null;
  enabled: boolean;
  nextRunAt: string | null;
  lastRunAt: string | null;
}

export interface WorkflowView {
  id: string;
  key: string;
  name: string;
  description: string | null;
  status: 'active' | 'archived' | string;
  latestVersion: number | null;
  latestVersionStatus: string | null;
  publishedVersion: number | null;
  publishedVersionId: string | null;
  triggers: WorkflowTriggerView[];
  createdAt: string | null;
  updatedAt: string | null;
}

export interface WorkflowVersionView {
  id: string;
  workflowId: string;
  version: number;
  status: 'draft' | 'published' | 'deprecated' | string;
  spec: Record<string, unknown>;
  specDigest: string | null;
  changelog: string | null;
  createdBy: string | null;
  createdAt: string | null;
  publishedAt: string | null;
  updatedAt: string | null;
  triggers: WorkflowTriggerView[];
}

export interface WorkflowDetailView {
  workflow: WorkflowView;
  versions: WorkflowVersionView[];
}

export interface WorkflowIssue {
  path: string;
  message: string;
}

export interface WorkflowValidationView {
  valid: boolean;
  errors: WorkflowIssue[];
  warnings: WorkflowIssue[];
}

export interface CreateWorkflowRequest {
  key: string;
  name: string;
  description?: string;
  spec: Record<string, unknown>;
  changelog?: string;
}

export interface CreateWorkflowVersionRequest {
  spec?: Record<string, unknown>;
  changelog?: string;
}

export interface UpdateWorkflowRequest {
  name?: string;
  description?: string;
  status?: 'active' | 'archived';
}

export interface WorkflowRunCreateRequest {
  workflowId: string;
  input?: Record<string, unknown>;
  idempotencyKey?: string;
}

export interface WorkflowRunView {
  id: string;
  workflowId: string;
  workflowKey: string;
  workflowName: string | null;
  workflowVersionId: string;
  workflowVersion: number;
  status: WorkflowRunStatus | string;
  triggerType: string;
  triggerKey: string;
  idempotencyKey: string | null;
  input: Record<string, unknown>;
  output: Record<string, unknown>;
  errorCode: string | null;
  errorMessage: string | null;
  currentStepId: string | null;
  attempt: number;
  maxAttempts: number;
  cancelRequested: boolean;
  requestedBy: string | null;
  createdAt: string | null;
  startedAt: string | null;
  endedAt: string | null;
  turnCount: number;
  stepCount: number;
}

export interface WorkflowTriggerResult {
  run: WorkflowRunView;
  created: boolean;
}

export interface WorkflowTurnView {
  id: string;
  seq: number;
  nodeId: string;
  nodeType: string;
  status: string;
  input: Record<string, unknown>;
  output: Record<string, unknown>;
  error: string | null;
  startedAt: string | null;
  endedAt: string | null;
}

export interface WorkflowStepView {
  id: string;
  turnSeq: number;
  seq: number;
  stepKey: string;
  nodeId: string;
  type: string;
  status: string;
  attempt: number;
  input: Record<string, unknown>;
  output: Record<string, unknown>;
  error: string | null;
  latencyMs: number | null;
  startedAt: string | null;
  endedAt: string | null;
}

export interface WorkflowEventView {
  id: string;
  seq: number;
  type: string;
  payload: Record<string, unknown>;
  createdAt: string | null;
}

export interface WorkflowCheckpointView {
  seq: number;
  stateVersion: number;
  createdAt: string | null;
}

export interface WorkflowRunDetailView {
  run: WorkflowRunView;
  turns: WorkflowTurnView[];
  steps: WorkflowStepView[];
  events: WorkflowEventView[];
  checkpoints: WorkflowCheckpointView[];
}
