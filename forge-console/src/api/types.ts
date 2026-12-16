export interface MeResponse {
  tenantId: string;
  tenantCode: string;
  tenantName: string;
  userId: string;
  roles: string[];
  scopes: string[];
  env: string;
  authMode: string;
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
