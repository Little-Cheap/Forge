-- 本地依赖初始化：只创建扩展、schema 与最小权限角色；表结构由各服务的 Flyway 迁移负责。
-- 生产环境由 DBA 按 02 文档创建角色与 schema，脚本仅作参考。

CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pgcrypto;

ALTER DATABASE forge SET timezone TO 'UTC';

CREATE ROLE forge_api LOGIN PASSWORD 'forge_api_local' NOBYPASSRLS;
CREATE ROLE forge_runtime LOGIN PASSWORD 'forge_runtime_local' NOBYPASSRLS;
CREATE ROLE forge_channel LOGIN PASSWORD 'forge_channel_local' NOBYPASSRLS;
CREATE ROLE forge_gateway LOGIN PASSWORD 'forge_gateway_local' NOBYPASSRLS;
CREATE ROLE forge_readonly LOGIN PASSWORD 'forge_readonly_local' NOBYPASSRLS;

CREATE SCHEMA cp AUTHORIZATION forge_api;
CREATE SCHEMA audit AUTHORIZATION forge_api;
CREATE SCHEMA rt AUTHORIZATION forge_runtime;
CREATE SCHEMA kb AUTHORIZATION forge_runtime;
CREATE SCHEMA ch AUTHORIZATION forge_channel;
CREATE SCHEMA gw AUTHORIZATION forge_gateway;

GRANT CONNECT ON DATABASE forge TO forge_api, forge_runtime, forge_channel, forge_gateway, forge_readonly;
GRANT USAGE ON SCHEMA public TO forge_api, forge_runtime, forge_channel, forge_gateway, forge_readonly;

-- 只读角色供 BI/排障使用；具体视图与脱敏在 M1 补充。
ALTER ROLE forge_readonly SET default_transaction_read_only = on;
