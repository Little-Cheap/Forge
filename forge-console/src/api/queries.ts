import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  apiDelete,
  apiDownload,
  apiGet,
  apiPatch,
  apiPost,
  apiPostForm,
  apiPut,
  channelGet,
  channelPost,
  channelPut,
  saveDownloadedFile,
} from './client';
import type {
  AppAccessPolicyView,
  AppDeploymentView,
  AppDetailView,
  AppPreviewView,
  AppTemplateView,
  AppValidationView,
  AppVersionView,
  AppView,
  AgentDetailView,
  AgentTemplateView,
  AgentView,
  ApprovalView,
  AuthConfigView,
  CreateAgentBatchRequest,
  CreateAgentRequest,
  CreateMcpServerRequest,
  CreateRunRequest,
  CreateTeamRequest,
  LocalLoginRequest,
  McpServerView,
  McpToolView,
  ToolPolicyView,
  ToolInvocationView,
  UpsertToolPolicyRequest,
  RunDetailView,
  RunView,
  TeamView,
  AskMessageView,
  AskSessionView,
  AuditLogQuery,
  AuditLogView,
  ChannelAppView,
  ChannelHealth,
  ChannelStatusView,
  ChannelTestSendRequest,
  ChannelTestSendResult,
  AssignTicketRequest,
  CreateAppRequest,
  CreateKnowledgeBaseRequest,
  CreateTicketCommentRequest,
  CreateTicketRequest,
  DeployAppRequest,
  DocumentDetailView,
  DocumentView,
  FeatureFlagView,
  FeedbackRequest,
  GatewayStatus,
  KnowledgeBaseView,
  MemberView,
  MeResponse,
  PageResponse,
  QualityMetrics,
  QualityQuery,
  ReportQuery,
  ReportResult,
  ReportRunQuery,
  ReportRunView,
  ReportScheduleRequest,
  ReportScheduleView,
  ReportTemplateView,
  SaveChannelAppRequest,
  SaveWeComAppRequest,
  WeComAppView,
  WeComTestSendRequest,
  TenantView,
  TicketCommentView,
  TicketDetailView,
  TicketQuery,
  TicketStats,
  TicketView,
  TransitionTicketRequest,
  UpdateAppAccessPolicyRequest,
  UpdateTenantRequest,
  CreateWorkflowRequest,
  CreateWorkflowVersionRequest,
  UpdateWorkflowRequest,
  WorkflowDetailView,
  WorkflowRunCreateRequest,
  WorkflowRunDetailView,
  WorkflowRunView,
  WorkflowTriggerResult,
  WorkflowValidationView,
  WorkflowVersionView,
  WorkflowView,
} from './types';

import { isRunActive } from '@/lib/runs';

export interface RunQuery {
  status?: string;
  teamId?: string;
  page?: number;
  pageSize?: number;
}

export interface ToolInvocationQuery {
  status?: string;
  toolRef?: string;
  page?: number;
  pageSize?: number;
}

export interface WorkflowRunQuery {
  workflowId?: string;
  status?: string;
  page?: number;
  pageSize?: number;
}

const keys = {
  me: ['me'] as const,
  authConfig: ['auth-config'] as const,
  tenant: (id: string) => ['tenant', id] as const,
  featureFlags: ['feature-flags'] as const,
  auditLogs: ['audit-logs'] as const,
  auditLogPage: (query: AuditLogQuery) => ['audit-logs', query] as const,
  channelHealth: ['channel-health'] as const,
  channelApp: ['channel-app', 'feishu'] as const,
  channelStatus: ['channel-app', 'feishu', 'status'] as const,
  wecomApp: ['channel-app', 'wecom'] as const,
  wecomStatus: ['channel-app', 'wecom', 'status'] as const,
  sessions: ['sessions'] as const,
  sessionMessages: (sessionId: string) => ['sessions', sessionId, 'messages'] as const,
  gatewayStatus: ['ask', 'gateway-status'] as const,
  knowledgeBases: ['knowledge-bases'] as const,
  documents: (kbId: string) => ['knowledge-bases', kbId, 'documents'] as const,
  document: (documentId: string) => ['documents', documentId] as const,
  tickets: ['tickets'] as const,
  ticketPage: (query: TicketQuery) => ['tickets', 'page', query] as const,
  ticketStats: ['tickets', 'stats'] as const,
  ticket: (ticketId: string) => ['tickets', ticketId] as const,
  ticketAssignees: ['tickets', 'assignees'] as const,
  quality: (query: QualityQuery) => ['analytics', 'quality', query] as const,
  reportTemplates: ['reports', 'templates'] as const,
  reportQuery: (query: ReportQuery) => ['reports', 'query', query] as const,
  reportSchedules: ['reports', 'schedules'] as const,
  reportRuns: (query: ReportRunQuery) => ['reports', 'runs', query] as const,
  reportRecipients: ['reports', 'recipients'] as const,
  apps: ['apps'] as const,
  app: (appId: string) => ['apps', appId] as const,
  appTemplates: ['app-templates'] as const,
  appPreview: (appId: string, version: number) => ['apps', appId, 'preview', version] as const,
  agentTemplates: ['agent-templates'] as const,
  agents: ['agents'] as const,
  agent: (agentId: string) => ['agents', agentId] as const,
  mcpServers: ['mcp', 'servers'] as const,
  mcpTools: (serverId?: string) => ['mcp', 'tools', serverId ?? 'all'] as const,
  toolPolicies: ['mcp', 'policies'] as const,
  approvals: (status: string) => ['mcp', 'approvals', status] as const,
  toolInvocations: (query: ToolInvocationQuery) => ['mcp', 'invocations', query] as const,
  teams: ['teams'] as const,
  runPage: (query: RunQuery) => ['runs', 'page', query] as const,
  runDetail: (runId: string) => ['runs', 'detail', runId] as const,
  workflows: ['workflows'] as const,
  workflow: (workflowId: string) => ['workflows', 'detail', workflowId] as const,
  workflowRunPage: (query: WorkflowRunQuery) => ['workflows', 'runs', 'page', query] as const,
  workflowRunDetail: (runId: string) => ['workflows', 'runs', 'detail', runId] as const,
};

export function useMe() {
  return useQuery({
    queryKey: keys.me,
    queryFn: ({ signal }) => apiGet<MeResponse>('/api/v1/me', signal),
    staleTime: 60_000,
    retry: false,
  });
}

export function useAuthConfig() {
  return useQuery({
    queryKey: keys.authConfig,
    queryFn: ({ signal }) => apiGet<AuthConfigView>('/api/v1/auth/config', signal),
    staleTime: 5 * 60_000,
  });
}

export function useLocalLogin() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: LocalLoginRequest) =>
      apiPost<MeResponse>('/api/v1/auth/local/login', request),
    onSuccess: (me) => {
      queryClient.setQueryData(keys.me, me);
      void queryClient.invalidateQueries();
    },
  });
}

export function useLogout() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: () => apiPost<void>('/api/v1/auth/logout'),
    onSuccess: () => {
      queryClient.clear();
    },
  });
}

export function useTenant(tenantId: string | undefined) {
  return useQuery({
    queryKey: keys.tenant(tenantId ?? ''),
    queryFn: ({ signal }) => apiGet<TenantView>(`/api/v1/tenants/${tenantId}`, signal),
    enabled: Boolean(tenantId),
  });
}

export function useUpdateTenant() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ id, request }: { id: string; request: UpdateTenantRequest }) =>
      apiPatch<TenantView>(`/api/v1/tenants/${id}`, request),
    onSuccess: (tenant) => {
      queryClient.setQueryData(keys.tenant(tenant.id), tenant);
      void queryClient.invalidateQueries({ queryKey: keys.me });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useFeatureFlags() {
  return useQuery({
    queryKey: keys.featureFlags,
    queryFn: ({ signal }) => apiGet<FeatureFlagView[]>('/api/v1/feature-flags', signal),
  });
}

export interface UpsertFeatureFlagVariables {
  key: string;
  enabled: boolean;
  config: Record<string, unknown>;
}

export function useUpsertFeatureFlag() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ key, enabled, config }: UpsertFeatureFlagVariables) =>
      apiPut<FeatureFlagView>(`/api/v1/feature-flags/${encodeURIComponent(key)}`, { enabled, config }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.featureFlags });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useDeleteFeatureFlag() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (key: string) => apiDelete(`/api/v1/feature-flags/${encodeURIComponent(key)}`),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.featureFlags });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function buildAuditLogPath(query: AuditLogQuery): string {
  const params = new URLSearchParams();
  const append = (key: string, value: string | number | undefined) => {
    if (value !== undefined && value !== '') {
      params.set(key, String(value));
    }
  };
  append('action', query.action);
  append('actorId', query.actorId);
  append('resourceType', query.resourceType);
  append('from', query.from);
  append('to', query.to);
  append('pageSize', query.pageSize);
  append('pageToken', query.pageToken);
  const suffix = params.toString();
  return suffix ? `/api/v1/audit-logs?${suffix}` : '/api/v1/audit-logs';
}

export function useAuditLogs(query: AuditLogQuery) {
  return useQuery({
    queryKey: keys.auditLogPage(query),
    queryFn: ({ signal }) => apiGet<PageResponse<AuditLogView>>(buildAuditLogPath(query), signal),
    placeholderData: keepPreviousData,
  });
}

export function useChannelHealth() {
  return useQuery({
    queryKey: keys.channelHealth,
    queryFn: ({ signal }) => channelGet<ChannelHealth>('/channels/health', signal),
    refetchInterval: 30_000,
    retry: 0,
  });
}

export function useChannelApp() {
  return useQuery({
    queryKey: keys.channelApp,
    queryFn: ({ signal }) => channelGet<ChannelAppView>('/api/v1/channel-apps/feishu', signal),
    retry: 0,
  });
}

export function useChannelStatus() {
  return useQuery({
    queryKey: keys.channelStatus,
    queryFn: ({ signal }) => channelGet<ChannelStatusView>('/api/v1/channel-apps/feishu/status', signal),
    retry: 0,
  });
}

export function useSaveChannelApp() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: SaveChannelAppRequest) =>
      channelPut<ChannelAppView>('/api/v1/channel-apps/feishu', request),
    onSuccess: (app) => {
      queryClient.setQueryData(keys.channelApp, app);
      void queryClient.invalidateQueries({ queryKey: keys.channelStatus });
    },
  });
}

export function useChannelSelfcheck() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: () => channelPost<ChannelStatusView>('/api/v1/channel-apps/feishu/selfcheck'),
    onSuccess: (status) => {
      queryClient.setQueryData(keys.channelStatus, status);
      void queryClient.invalidateQueries({ queryKey: keys.channelApp });
    },
  });
}

export function useChannelTestSend() {
  return useMutation({
    mutationFn: (request: ChannelTestSendRequest) =>
      channelPost<ChannelTestSendResult>('/api/v1/channel-apps/feishu/test', request),
  });
}

export function useWeComChannelApp() {
  return useQuery({
    queryKey: keys.wecomApp,
    queryFn: ({ signal }) => channelGet<WeComAppView>('/api/v1/channel-apps/wecom', signal),
    retry: 0,
  });
}

export function useWeComChannelStatus() {
  return useQuery({
    queryKey: keys.wecomStatus,
    queryFn: ({ signal }) =>
      channelGet<ChannelStatusView>('/api/v1/channel-apps/wecom/status', signal),
    retry: 0,
  });
}

export function useSaveWeComChannelApp() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: SaveWeComAppRequest) =>
      channelPut<WeComAppView>('/api/v1/channel-apps/wecom', request),
    onSuccess: (app) => {
      queryClient.setQueryData(keys.wecomApp, app);
      void queryClient.invalidateQueries({ queryKey: keys.wecomStatus });
    },
  });
}

export function useWeComChannelSelfcheck() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: () => channelPost<ChannelStatusView>('/api/v1/channel-apps/wecom/selfcheck'),
    onSuccess: (status) => {
      queryClient.setQueryData(keys.wecomStatus, status);
      void queryClient.invalidateQueries({ queryKey: keys.wecomApp });
    },
  });
}

export function useWeComChannelTestSend() {
  return useMutation({
    mutationFn: (request: WeComTestSendRequest) =>
      channelPost<ChannelTestSendResult>('/api/v1/channel-apps/wecom/test', request),
  });
}

export function useGatewayStatus() {
  return useQuery({
    queryKey: keys.gatewayStatus,
    queryFn: ({ signal }) => apiGet<GatewayStatus>('/api/v1/ask/gateway-status', signal),
    staleTime: 30_000,
    retry: 0,
  });
}

export function useSessions() {
  return useQuery({
    queryKey: keys.sessions,
    queryFn: ({ signal }) => apiGet<PageResponse<AskSessionView>>('/api/v1/sessions?pageSize=50', signal),
  });
}

export function useCreateSession() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: { title?: string } = {}) =>
      apiPost<AskSessionView>('/api/v1/sessions', request),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.sessions });
    },
  });
}

export function useDeleteSession() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (sessionId: string) => apiDelete(`/api/v1/sessions/${sessionId}`),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.sessions });
    },
  });
}

export function useSessionMessages(sessionId: string | undefined) {
  return useQuery({
    queryKey: keys.sessionMessages(sessionId ?? ''),
    queryFn: ({ signal }) =>
      apiGet<AskMessageView[]>(`/api/v1/sessions/${sessionId}/messages`, signal),
    enabled: Boolean(sessionId),
  });
}

export function useSendFeedback() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ messageId, ...request }: { messageId: string } & FeedbackRequest) =>
      apiPost<AskMessageView>(`/api/v1/messages/${messageId}/feedback`, request),
    onSuccess: (message) => {
      void queryClient.invalidateQueries({ queryKey: keys.sessionMessages(message.sessionId) });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useKnowledgeBases() {
  return useQuery({
    queryKey: keys.knowledgeBases,
    queryFn: ({ signal }) => apiGet<KnowledgeBaseView[]>('/api/v1/knowledge-bases', signal),
  });
}

export function useCreateKnowledgeBase() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: CreateKnowledgeBaseRequest) =>
      apiPost<KnowledgeBaseView>('/api/v1/knowledge-bases', request),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.knowledgeBases });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useDeleteKnowledgeBase() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (kbId: string) => apiDelete(`/api/v1/knowledge-bases/${kbId}`),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.knowledgeBases });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useDocuments(kbId: string | undefined) {
  return useQuery({
    queryKey: keys.documents(kbId ?? ''),
    queryFn: ({ signal }) =>
      apiGet<PageResponse<DocumentView>>(
        `/api/v1/knowledge-bases/${kbId}/documents?pageSize=50`,
        signal,
      ),
    enabled: Boolean(kbId),
  });
}

export function useUploadDocument() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ kbId, file }: { kbId: string; file: File }) => {
      const form = new FormData();
      form.append('kbId', kbId);
      form.append('file', file);
      return apiPostForm<DocumentView>('/api/v1/documents', form);
    },
    onSuccess: (document) => {
      void queryClient.invalidateQueries({ queryKey: keys.documents(document.kbId) });
      void queryClient.invalidateQueries({ queryKey: keys.knowledgeBases });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useReindexDocument() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (documentId: string) =>
      apiPost<DocumentView>(`/api/v1/documents/${documentId}:reindex`),
    onSuccess: (document) => {
      void queryClient.invalidateQueries({ queryKey: keys.documents(document.kbId) });
      void queryClient.invalidateQueries({ queryKey: keys.document(document.id) });
      void queryClient.invalidateQueries({ queryKey: keys.knowledgeBases });
    },
  });
}

export function useDeleteDocument() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ documentId }: { documentId: string; kbId: string }) =>
      apiDelete(`/api/v1/documents/${documentId}`),
    onSuccess: (_data, variables) => {
      void queryClient.invalidateQueries({ queryKey: keys.documents(variables.kbId) });
      void queryClient.invalidateQueries({ queryKey: keys.knowledgeBases });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useDocumentDetail(documentId: string | undefined) {
  return useQuery({
    queryKey: keys.document(documentId ?? ''),
    queryFn: ({ signal }) =>
      apiGet<DocumentDetailView>(`/api/v1/documents/${documentId}`, signal),
    enabled: Boolean(documentId),
  });
}

export function buildTicketPath(query: TicketQuery): string {
  const params = new URLSearchParams();
  const append = (key: string, value: string | number | undefined) => {
    if (value !== undefined && value !== '') {
      params.set(key, String(value));
    }
  };
  append('queue', query.queue);
  append('status', query.status);
  append('priority', query.priority);
  append('type', query.type);
  append('source', query.source);
  append('assigneeId', query.assigneeId);
  append('sort', query.sort);
  append('pageSize', query.pageSize);
  append('pageToken', query.pageToken);
  const suffix = params.toString();
  return suffix ? `/api/v1/tickets?${suffix}` : '/api/v1/tickets';
}

export function useTickets(query: TicketQuery) {
  return useQuery({
    queryKey: keys.ticketPage(query),
    queryFn: ({ signal }) => apiGet<PageResponse<TicketView>>(buildTicketPath(query), signal),
    placeholderData: keepPreviousData,
  });
}

export function useTicketStats() {
  return useQuery({
    queryKey: keys.ticketStats,
    queryFn: ({ signal }) => apiGet<TicketStats>('/api/v1/tickets/stats', signal),
  });
}

export function useTicket(ticketId: string | undefined) {
  return useQuery({
    queryKey: keys.ticket(ticketId ?? ''),
    queryFn: ({ signal }) => apiGet<TicketDetailView>(`/api/v1/tickets/${ticketId}`, signal),
    enabled: Boolean(ticketId),
  });
}

export function useTicketAssignees(enabled = true) {
  return useQuery({
    queryKey: keys.ticketAssignees,
    queryFn: ({ signal }) => apiGet<MemberView[]>('/api/v1/tickets/assignees', signal),
    enabled,
    retry: 0,
  });
}

export function useCreateTicket() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: CreateTicketRequest) => apiPost<TicketView>('/api/v1/tickets', request),
    onSuccess: (ticket) => {
      void queryClient.invalidateQueries({ queryKey: keys.tickets });
      void queryClient.invalidateQueries({ queryKey: keys.sessions });
      if (ticket.sessionId) {
        void queryClient.invalidateQueries({ queryKey: keys.sessionMessages(ticket.sessionId) });
      }
    },
  });
}

export function useAssignTicket() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ ticketId, request }: { ticketId: string; request: AssignTicketRequest }) =>
      apiPost<TicketView>(`/api/v1/tickets/${ticketId}:assign`, request),
    onSuccess: (ticket) => {
      void queryClient.invalidateQueries({ queryKey: keys.tickets });
      void queryClient.invalidateQueries({ queryKey: keys.ticket(ticket.id) });
    },
  });
}

export function useTransitionTicket() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ ticketId, request }: { ticketId: string; request: TransitionTicketRequest }) =>
      apiPost<TicketView>(`/api/v1/tickets/${ticketId}:transition`, request),
    onSuccess: (ticket) => {
      void queryClient.invalidateQueries({ queryKey: keys.tickets });
      void queryClient.invalidateQueries({ queryKey: keys.ticket(ticket.id) });
    },
  });
}

export function useAddTicketComment() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ ticketId, request }: { ticketId: string; request: CreateTicketCommentRequest }) =>
      apiPost<TicketCommentView>(`/api/v1/tickets/${ticketId}/comments`, request),
    onSuccess: (comment) => {
      void queryClient.invalidateQueries({ queryKey: keys.tickets });
      void queryClient.invalidateQueries({ queryKey: keys.ticket(comment.ticketId) });
    },
  });
}

// ---------- P2 质量看板 ----------

export function buildQualityPath(query: QualityQuery): string {
  const params = new URLSearchParams();
  if (query.from) {
    params.set('from', query.from);
  }
  if (query.to) {
    params.set('to', query.to);
  }
  if (query.channel) {
    params.set('channel', query.channel);
  }
  const suffix = params.toString();
  return suffix ? `/api/v1/analytics/quality?${suffix}` : '/api/v1/analytics/quality';
}

export function useQualityMetrics(query: QualityQuery) {
  return useQuery({
    queryKey: keys.quality(query),
    queryFn: ({ signal }) => apiGet<QualityMetrics>(buildQualityPath(query), signal),
    placeholderData: keepPreviousData,
  });
}

// ---------- P2 报表中心 ----------

export function buildReportQueryPath(query: ReportQuery): string {
  const params = new URLSearchParams();
  const append = (key: string, value: string | number | undefined) => {
    if (value !== undefined && value !== '') {
      params.set(key, String(value));
    }
  };
  append('templateKey', query.templateKey);
  append('from', query.from);
  append('to', query.to);
  append('channel', query.channel);
  append('status', query.status);
  append('priority', query.priority);
  append('source', query.source);
  append('type', query.type);
  append('page', query.page);
  append('pageSize', query.pageSize);
  return `/api/v1/reports/query?${params.toString()}`;
}

export function buildReportExportPath(query: Omit<ReportQuery, 'page' | 'pageSize'>): string {
  const params = new URLSearchParams();
  const append = (key: string, value: string | undefined) => {
    if (value !== undefined && value !== '') {
      params.set(key, value);
    }
  };
  append('templateKey', query.templateKey);
  append('from', query.from);
  append('to', query.to);
  append('channel', query.channel);
  append('status', query.status);
  append('priority', query.priority);
  append('source', query.source);
  append('type', query.type);
  return `/api/v1/reports/export?${params.toString()}`;
}

export function useReportTemplates() {
  return useQuery({
    queryKey: keys.reportTemplates,
    queryFn: ({ signal }) => apiGet<ReportTemplateView[]>('/api/v1/reports/templates', signal),
    staleTime: 5 * 60_000,
  });
}

export function useReportQuery(query: ReportQuery) {
  return useQuery({
    queryKey: keys.reportQuery(query),
    queryFn: ({ signal }) => apiGet<ReportResult>(buildReportQueryPath(query), signal),
    enabled: Boolean(query.templateKey),
    placeholderData: keepPreviousData,
  });
}

export function useDownloadReport() {
  return useMutation({
    mutationFn: async (query: Omit<ReportQuery, 'page' | 'pageSize'>) => {
      const file = await apiDownload(buildReportExportPath(query));
      saveDownloadedFile(file);
      return file.filename;
    },
  });
}

export function useReportSchedules(enabled = true) {
  return useQuery({
    queryKey: keys.reportSchedules,
    queryFn: ({ signal }) =>
      apiGet<PageResponse<ReportScheduleView>>('/api/v1/reports/schedules?pageSize=100', signal),
    enabled,
    retry: 0,
  });
}

export function useReportRecipients(enabled: boolean) {
  return useQuery({
    queryKey: keys.reportRecipients,
    queryFn: ({ signal }) => apiGet<MemberView[]>('/api/v1/reports/recipients', signal),
    enabled,
    retry: 0,
  });
}

export function useCreateReportSchedule() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: ReportScheduleRequest) =>
      apiPost<ReportScheduleView>('/api/v1/reports/schedules', request),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.reportSchedules });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useUpdateReportSchedule() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ id, request }: { id: string; request: ReportScheduleRequest }) =>
      apiPut<ReportScheduleView>(`/api/v1/reports/schedules/${id}`, request),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.reportSchedules });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useDeleteReportSchedule() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (id: string) => apiDelete(`/api/v1/reports/schedules/${id}`),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.reportSchedules });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useRunReportNow() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (id: string) =>
      apiPost<ReportRunView>(`/api/v1/reports/schedules/${id}:run-now`),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.reportSchedules });
      void queryClient.invalidateQueries({ queryKey: ['reports', 'runs'] });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useReportRuns(query: ReportRunQuery) {
  return useQuery({
    queryKey: keys.reportRuns(query),
    queryFn: ({ signal }) => {
      const params = new URLSearchParams();
      if (query.scheduleId) {
        params.set('scheduleId', query.scheduleId);
      }
      if (query.status) {
        params.set('status', query.status);
      }
      params.set('page', String(query.page ?? 1));
      params.set('pageSize', String(query.pageSize ?? 20));
      return apiGet<PageResponse<ReportRunView>>(`/api/v1/reports/runs?${params.toString()}`, signal);
    },
    placeholderData: keepPreviousData,
  });
}

export function useRetryReportRun() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (id: string) => apiPost<ReportRunView>(`/api/v1/reports/runs/${id}:retry`),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['reports', 'runs'] });
      void queryClient.invalidateQueries({ queryKey: keys.reportSchedules });
    },
  });
}

// ---------------------------------------------------------------- P3 应用平台

export function useApps() {
  return useQuery({
    queryKey: keys.apps,
    queryFn: ({ signal }) => apiGet<AppView[]>('/api/v1/apps', signal),
  });
}

export function useAppTemplates() {
  return useQuery({
    queryKey: keys.appTemplates,
    queryFn: ({ signal }) => apiGet<AppTemplateView[]>('/api/v1/app-templates', signal),
    staleTime: 300_000,
  });
}

export function useApp(appId: string | undefined) {
  return useQuery({
    queryKey: keys.app(appId ?? ''),
    queryFn: ({ signal }) => apiGet<AppDetailView>(`/api/v1/apps/${appId}`, signal),
    enabled: Boolean(appId),
  });
}

export function useAppPreview(appId: string | undefined, version: number | null) {
  return useQuery({
    queryKey: keys.appPreview(appId ?? '', version ?? 0),
    queryFn: ({ signal }) =>
      apiGet<AppPreviewView>(`/api/v1/apps/${appId}/versions/${version}/preview`, signal),
    enabled: Boolean(appId && version),
  });
}

export function useCreateApp() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: CreateAppRequest) => apiPost<AppDetailView>('/api/v1/apps', request),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.apps });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useCreateAppVersion(appId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (changelog?: string) =>
      apiPost<AppVersionView>(`/api/v1/apps/${appId}/versions`, { changelog }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.app(appId) });
      void queryClient.invalidateQueries({ queryKey: keys.apps });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useValidateAppVersion(appId: string) {
  return useMutation({
    mutationFn: (version: number) =>
      apiPost<AppValidationView>(`/api/v1/apps/${appId}/versions/${version}:validate`),
  });
}

export function usePublishAppVersion(appId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (version: number) =>
      apiPost<AppVersionView>(`/api/v1/apps/${appId}/versions/${version}:publish`),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.app(appId) });
      void queryClient.invalidateQueries({ queryKey: keys.apps });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useDeployApp(appId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: DeployAppRequest) =>
      apiPost<AppDeploymentView>(`/api/v1/apps/${appId}/deployments`, request),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.app(appId) });
      void queryClient.invalidateQueries({ queryKey: keys.apps });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useRollbackDeployment(appId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (deploymentId: string) =>
      apiPost<AppDeploymentView>(`/api/v1/deployments/${deploymentId}:rollback`),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.app(appId) });
      void queryClient.invalidateQueries({ queryKey: keys.apps });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useUpdateAppAccess(appId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: UpdateAppAccessPolicyRequest) =>
      apiPut<AppAccessPolicyView>(`/api/v1/apps/${appId}/access`, request),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.app(appId) });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

// ---------------------------------------------------------------- P4 多智能体

export function useAgentTemplates() {
  return useQuery({
    queryKey: keys.agentTemplates,
    queryFn: ({ signal }) => apiGet<AgentTemplateView[]>('/api/v1/agent-templates', signal),
    staleTime: 300_000,
  });
}

export function useAgents() {
  return useQuery({
    queryKey: keys.agents,
    queryFn: ({ signal }) => apiGet<AgentView[]>('/api/v1/agents', signal),
  });
}

export function useAgent(agentId: string | undefined) {
  return useQuery({
    queryKey: keys.agent(agentId ?? ''),
    queryFn: ({ signal }) => apiGet<AgentDetailView>(`/api/v1/agents/${agentId}`, signal),
    enabled: Boolean(agentId),
  });
}

export function useCreateAgent() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: CreateAgentRequest) =>
      apiPost<AgentDetailView>('/api/v1/agents', request),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.agents });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useBatchCreateAgents() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: CreateAgentBatchRequest) =>
      apiPost<AgentView[]>('/api/v1/agents/batch', request),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.agents });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useTeams() {
  return useQuery({
    queryKey: keys.teams,
    queryFn: ({ signal }) => apiGet<TeamView[]>('/api/v1/teams', signal),
  });
}

export function useCreateTeam() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: CreateTeamRequest) => apiPost<TeamView>('/api/v1/teams', request),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.teams });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function buildRunPath(query: RunQuery): string {
  const params = new URLSearchParams();
  if (query.status) {
    params.set('status', query.status);
  }
  if (query.teamId) {
    params.set('teamId', query.teamId);
  }
  params.set('page', String(query.page ?? 1));
  params.set('pageSize', String(query.pageSize ?? 20));
  return `/api/v1/runs?${params.toString()}`;
}

export function useRuns(query: RunQuery) {
  return useQuery({
    queryKey: keys.runPage(query),
    queryFn: ({ signal }) => apiGet<PageResponse<RunView>>(buildRunPath(query), signal),
    placeholderData: keepPreviousData,
    refetchInterval: 4000,
  });
}

export function useRun(runId: string | undefined) {
  return useQuery({
    queryKey: keys.runDetail(runId ?? ''),
    queryFn: ({ signal }) => apiGet<RunDetailView>(`/api/v1/runs/${runId}`, signal),
    enabled: Boolean(runId),
    refetchInterval: (query) => {
      const data = query.state.data as RunDetailView | undefined;
      return data && isRunActive(data.run.status) ? 2500 : false;
    },
  });
}

export function useCreateRun() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: CreateRunRequest) => apiPost<RunView>('/api/v1/runs', request),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['runs'] });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useCancelRun() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (runId: string) => apiPost<RunView>(`/api/v1/runs/${runId}:cancel`),
    onSuccess: (run) => {
      void queryClient.invalidateQueries({ queryKey: keys.runDetail(run.id) });
      void queryClient.invalidateQueries({ queryKey: ['runs', 'page'] });
    },
  });
}

export function useResumeRun() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (runId: string) => apiPost<RunView>(`/api/v1/runs/${runId}:resume`),
    onSuccess: (run) => {
      void queryClient.invalidateQueries({ queryKey: keys.runDetail(run.id) });
      void queryClient.invalidateQueries({ queryKey: ['runs', 'page'] });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useMcpServers() {
  return useQuery({
    queryKey: keys.mcpServers,
    queryFn: ({ signal }) => apiGet<McpServerView[]>('/api/v1/mcp-servers', signal),
  });
}

export function useMcpTools(serverId?: string) {
  return useQuery({
    queryKey: keys.mcpTools(serverId),
    queryFn: ({ signal }) => apiGet<McpToolView[]>(
      `/api/v1/mcp-tools${serverId ? `?serverId=${serverId}` : ''}`, signal),
    enabled: serverId !== 'none',
  });
}

export function useToolPolicies() {
  return useQuery({
    queryKey: keys.toolPolicies,
    queryFn: ({ signal }) => apiGet<ToolPolicyView[]>('/api/v1/tool-policies', signal),
  });
}

function invalidateMcp(queryClient: ReturnType<typeof useQueryClient>) {
  void queryClient.invalidateQueries({ queryKey: ['mcp'] });
  void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
}

export function useCreateMcpServer() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: CreateMcpServerRequest) =>
      apiPost<McpServerView>('/api/v1/mcp-servers', request),
    onSuccess: () => invalidateMcp(queryClient),
  });
}

export function useMcpAction(action: 'discover' | 'test' | 'publish' | 'enable' | 'disable') {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (serverId: string) =>
      apiPost<McpServerView>(`/api/v1/mcp-servers/${serverId}:${action}`),
    onSuccess: () => invalidateMcp(queryClient),
  });
}

export function useUpdateMcpServer() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ serverId, request }: {
      serverId: string;
      request: Omit<CreateMcpServerRequest, 'key'>;
    }) => apiPatch<McpServerView>(`/api/v1/mcp-servers/${serverId}`, request),
    onSuccess: () => invalidateMcp(queryClient),
  });
}

export function useUpdateMcpTool() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ toolId, request }: {
      toolId: string;
      request: { riskLevel?: string; defaultPolicy?: string; enabled?: boolean; description?: string };
    }) => apiPatch<McpToolView>(`/api/v1/mcp-tools/${toolId}`, request),
    onSuccess: () => invalidateMcp(queryClient),
  });
}

export function useUpsertToolPolicy() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: UpsertToolPolicyRequest) =>
      apiPost<ToolPolicyView>('/api/v1/tool-policies', request),
    onSuccess: () => invalidateMcp(queryClient),
  });
}

export function useDeleteToolPolicy() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (policyId: string) => apiDelete(`/api/v1/tool-policies/${policyId}`),
    onSuccess: () => invalidateMcp(queryClient),
  });
}

export function useApprovals(status = 'pending') {
  return useQuery({
    queryKey: keys.approvals(status),
    queryFn: ({ signal }) => apiGet<PageResponse<ApprovalView>>(
      `/api/v1/approvals?status=${status}&pageSize=50`, signal),
    refetchInterval: 5000,
  });
}

export function useApprovalDecision() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ approvalId, decision, comment }: {
      approvalId: string;
      decision: 'APPROVE' | 'REJECT';
      comment?: string;
    }) => apiPost<ApprovalView>(`/api/v1/approvals/${approvalId}/decision`, { decision, comment }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['mcp', 'approvals'] });
      void queryClient.invalidateQueries({ queryKey: ['runs'] });
      void queryClient.invalidateQueries({ queryKey: ['workflows', 'runs'] });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

function buildToolInvocationPath(query: ToolInvocationQuery): string {
  const params = new URLSearchParams();
  if (query.status) {
    params.set('status', query.status);
  }
  if (query.toolRef) {
    params.set('toolRef', query.toolRef);
  }
  params.set('page', String(query.page ?? 1));
  params.set('pageSize', String(query.pageSize ?? 20));
  return `/api/v1/tool-invocations?${params.toString()}`;
}

export function useToolInvocations(query: ToolInvocationQuery) {
  return useQuery({
    queryKey: keys.toolInvocations(query),
    queryFn: ({ signal }) => apiGet<PageResponse<ToolInvocationView>>(
      buildToolInvocationPath(query), signal),
    placeholderData: keepPreviousData,
    refetchInterval: 5000,
  });
}

// ---------------------------------------------------------------- P5 跨系统编排

export function useWorkflows() {
  return useQuery({
    queryKey: keys.workflows,
    queryFn: ({ signal }) => apiGet<WorkflowView[]>('/api/v1/workflows', signal),
  });
}

export function useWorkflow(workflowId: string | undefined) {
  return useQuery({
    queryKey: keys.workflow(workflowId ?? ''),
    queryFn: ({ signal }) => apiGet<WorkflowDetailView>(`/api/v1/workflows/${workflowId}`, signal),
    enabled: Boolean(workflowId),
  });
}

export function useCreateWorkflow() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: CreateWorkflowRequest) =>
      apiPost<WorkflowDetailView>('/api/v1/workflows', request),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.workflows });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useUpdateWorkflow() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ workflowId, request }: { workflowId: string; request: UpdateWorkflowRequest }) =>
      apiPatch<WorkflowDetailView>(`/api/v1/workflows/${workflowId}`, request),
    onSuccess: (detail) => {
      queryClient.setQueryData(keys.workflow(detail.workflow.id), detail);
      void queryClient.invalidateQueries({ queryKey: keys.workflows });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useCreateWorkflowVersion() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ workflowId, request }: {
      workflowId: string;
      request?: CreateWorkflowVersionRequest;
    }) => apiPost<WorkflowVersionView>(
      `/api/v1/workflows/${workflowId}/versions`, request ?? {}),
    onSuccess: (_version, variables) => {
      void queryClient.invalidateQueries({ queryKey: keys.workflow(variables.workflowId) });
      void queryClient.invalidateQueries({ queryKey: keys.workflows });
    },
  });
}

export function useUpdateWorkflowVersion() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ workflowId, version, request }: {
      workflowId: string;
      version: number;
      request: CreateWorkflowVersionRequest;
    }) => apiPut<WorkflowVersionView>(
      `/api/v1/workflows/${workflowId}/versions/${version}`, request),
    onSuccess: (_version, variables) => {
      void queryClient.invalidateQueries({ queryKey: keys.workflow(variables.workflowId) });
      void queryClient.invalidateQueries({ queryKey: keys.workflows });
    },
  });
}

export function useValidateWorkflowVersion() {
  return useMutation({
    mutationFn: ({ workflowId, version }: { workflowId: string; version: number }) =>
      apiPost<WorkflowValidationView>(
        `/api/v1/workflows/${workflowId}/versions/${version}:validate`),
  });
}

export function usePublishWorkflowVersion() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ workflowId, version }: { workflowId: string; version: number }) =>
      apiPost<WorkflowVersionView>(
        `/api/v1/workflows/${workflowId}/versions/${version}:publish`),
    onSuccess: (_version, variables) => {
      void queryClient.invalidateQueries({ queryKey: keys.workflow(variables.workflowId) });
      void queryClient.invalidateQueries({ queryKey: keys.workflows });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function buildWorkflowRunPath(query: WorkflowRunQuery): string {
  const params = new URLSearchParams();
  if (query.workflowId) {
    params.set('workflowId', query.workflowId);
  }
  if (query.status) {
    params.set('status', query.status);
  }
  params.set('page', String(query.page ?? 1));
  params.set('pageSize', String(query.pageSize ?? 20));
  return `/api/v1/workflow-runs?${params.toString()}`;
}

export function useWorkflowRuns(query: WorkflowRunQuery) {
  return useQuery({
    queryKey: keys.workflowRunPage(query),
    queryFn: ({ signal }) => apiGet<PageResponse<WorkflowRunView>>(
      buildWorkflowRunPath(query), signal),
    placeholderData: keepPreviousData,
    refetchInterval: 4000,
  });
}

export function useWorkflowRun(runId: string | undefined) {
  return useQuery({
    queryKey: keys.workflowRunDetail(runId ?? ''),
    queryFn: ({ signal }) => apiGet<WorkflowRunDetailView>(
      `/api/v1/workflow-runs/${runId}`, signal),
    enabled: Boolean(runId),
    refetchInterval: (query) => {
      const data = query.state.data as WorkflowRunDetailView | undefined;
      return data && isRunActive(data.run.status) ? 2500 : false;
    },
  });
}

export function useTriggerWorkflow() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: WorkflowRunCreateRequest) =>
      apiPost<WorkflowTriggerResult>('/api/v1/workflow-runs', request),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['workflows', 'runs'] });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}

export function useCancelWorkflowRun() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (runId: string) =>
      apiPost<WorkflowRunView>(`/api/v1/workflow-runs/${runId}:cancel`),
    onSuccess: (run) => {
      void queryClient.invalidateQueries({ queryKey: keys.workflowRunDetail(run.id) });
      void queryClient.invalidateQueries({ queryKey: ['workflows', 'runs', 'page'] });
    },
  });
}

export function useResumeWorkflowRun() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (runId: string) =>
      apiPost<WorkflowRunView>(`/api/v1/workflow-runs/${runId}:resume`),
    onSuccess: (run) => {
      void queryClient.invalidateQueries({ queryKey: keys.workflowRunDetail(run.id) });
      void queryClient.invalidateQueries({ queryKey: ['workflows', 'runs', 'page'] });
      void queryClient.invalidateQueries({ queryKey: keys.auditLogs });
    },
  });
}
