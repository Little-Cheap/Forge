import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { apiDelete, apiGet, apiPatch, apiPut, channelGet } from './client';
import type {
  AuditLogQuery,
  AuditLogView,
  ChannelHealth,
  FeatureFlagView,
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
