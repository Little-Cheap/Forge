-- Testcontainers 初始化：扩展 + 非超级用户角色 + 各服务 schema。
-- 必须使用非超级用户执行迁移与查询，否则超级用户会绕过 RLS，测不出越权。

CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE ROLE forge_test LOGIN PASSWORD 'forge_test' NOBYPASSRLS;

CREATE SCHEMA cp AUTHORIZATION forge_test;
CREATE SCHEMA audit AUTHORIZATION forge_test;
CREATE SCHEMA rt AUTHORIZATION forge_test;
CREATE SCHEMA kb AUTHORIZATION forge_test;
CREATE SCHEMA ch AUTHORIZATION forge_test;
CREATE SCHEMA gw AUTHORIZATION forge_test;

GRANT USAGE ON SCHEMA public TO forge_test;
