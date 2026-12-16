import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { apiDelete, apiGet, apiPatch, apiPost, apiPostForm, apiPut, channelGet, channelPost, channelPut } from './client';
import type {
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
  CreateKnowledgeBaseRequest,
  CreateTicketCommentRequest,
  CreateTicketRequest,
  DocumentDetailView,
  DocumentView,
  FeatureFlagView,
  FeedbackRequest,
  GatewayStatus,
  KnowledgeBaseView,
  MemberView,
  MeResponse,
  PageResponse,
  SaveChannelAppRequest,
  TenantView,
  TicketCommentView,
  TicketDetailView,
  TicketQuery,
  TicketStats,
  TicketView,
  TransitionTicketRequest,
  UpdateTenantRequest,
} from './types';

const keys = {
  me: ['me'] as const,
  tenant: (id: string) => ['tenant', id] as const,
  featureFlags: ['feature-flags'] as const,
  auditLogs: ['audit-logs'] as const,
  auditLogPage: (query: AuditLogQuery) => ['audit-logs', query] as const,
  channelHealth: ['channel-health'] as const,
  channelApp: ['channel-app', 'feishu'] as const,
  channelStatus: ['channel-app', 'feishu', 'status'] as const,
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
};

export function useMe() {
  return useQuery({
    queryKey: keys.me,
    queryFn: ({ signal }) => apiGet<MeResponse>('/api/v1/me', signal),
    staleTime: 60_000,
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
