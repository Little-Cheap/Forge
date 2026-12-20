/// <reference types="vite/client" />

interface ImportMetaEnv {
  readonly VITE_FORGE_API_BASE?: string;
  readonly VITE_FORGE_CHANNEL_BASE?: string;
}

interface ImportMeta {
  readonly env: ImportMetaEnv;
}
