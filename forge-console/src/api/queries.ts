import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { apiDelete, apiGet, apiPatch, apiPost, apiPostForm, apiPut, channelGet } from './client';
import type {
  AskMessageView,
  AskSessionView,
  AuditLogQuery,
  AuditLogView,
  ChannelHealth,
  CreateKnowledgeBaseRequest,
  DocumentDetailView,
  DocumentView,
  FeatureFlagView,
  FeedbackRequest,
  GatewayStatus,
  KnowledgeBaseView,
  MeResponse,
  PageResponse,
  TenantView,
  UpdateTenantRequest,
} from './types';

const keys = {
  me: ['me'] as const,
  tenant: (id: string) => ['tenant', id] as const,
  featureFlags: ['feature-flags'] as const,
  auditLogs: ['audit-logs'] as const,
  auditLogPage: (query: AuditLogQuery) => ['audit-logs', query] as const,
  channelHealth: ['channel-health'] as const,
  sessions: ['sessions'] as const,
  sessionMessages: (sessionId: string) => ['sessions', sessionId, 'messages'] as const,
  gatewayStatus: ['ask', 'gateway-status'] as const,
  knowledgeBases: ['knowledge-bases'] as const,
  documents: (kbId: string) => ['knowledge-bases', kbId, 'documents'] as const,
  document: (documentId: string) => ['documents', documentId] as const,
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
