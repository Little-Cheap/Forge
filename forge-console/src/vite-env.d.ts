/// <reference types="vite/client" />

interface ImportMetaEnv {
  readonly VITE_FORGE_API_BASE?: string;
  readonly VITE_FORGE_CHANNEL_BASE?: string;
  readonly VITE_FORGE_TENANT_ID?: string;
  readonly VITE_FORGE_USER_ID?: string;
  readonly VITE_FORGE_ROLES?: string;
}

interface ImportMeta {
  readonly env: ImportMetaEnv;
}
