import { useSyncExternalStore } from 'react';

export interface DevIdentity {
  tenantId: string;
  userId: string;
  roles: string;
}

const STORAGE_KEY = 'forge.console.devIdentity.v1';

// 与 forge-api application.yaml 的本地种子保持一致，保证首次启动即可联调。
export const DEFAULT_DEV_IDENTITY: DevIdentity = {
  tenantId: import.meta.env.VITE_FORGE_TENANT_ID || '018f0000-0000-7000-8000-000000000001',
  userId: import.meta.env.VITE_FORGE_USER_ID || '018f0000-0000-7000-8000-000000000101',
  roles: import.meta.env.VITE_FORGE_ROLES || 'tenant_admin,agent_developer',
};

function readStored(): DevIdentity | null {
  if (typeof window === 'undefined') {
    return null;
  }
  try {
    const raw = window.localStorage.getItem(STORAGE_KEY);
    if (!raw) {
      return null;
    }
    const parsed = JSON.parse(raw) as Partial<DevIdentity>;
    if (!parsed.tenantId || !parsed.userId || !parsed.roles) {
      return null;
    }
    return { tenantId: parsed.tenantId, userId: parsed.userId, roles: parsed.roles };
  } catch {
    return null;
  }
}

let current: DevIdentity = readStored() ?? DEFAULT_DEV_IDENTITY;
const listeners = new Set<() => void>();

export function getDevIdentity(): DevIdentity {
  return current;
}

export function setDevIdentity(next: DevIdentity): void {
  current = {
    tenantId: next.tenantId.trim(),
    userId: next.userId.trim(),
    roles: next.roles
      .split(',')
      .map((role) => role.trim())
      .filter(Boolean)
      .join(','),
  };
  if (typeof window !== 'undefined') {
    window.localStorage.setItem(STORAGE_KEY, JSON.stringify(current));
  }
  listeners.forEach((listener) => listener());
}

export function resetDevIdentity(): DevIdentity {
  if (typeof window !== 'undefined') {
    window.localStorage.removeItem(STORAGE_KEY);
  }
  current = DEFAULT_DEV_IDENTITY;
  listeners.forEach((listener) => listener());
  return current;
}

function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function useDevIdentity(): DevIdentity {
  return useSyncExternalStore(subscribe, getDevIdentity, getDevIdentity);
}
