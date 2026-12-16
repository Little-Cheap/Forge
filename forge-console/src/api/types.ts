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
