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
