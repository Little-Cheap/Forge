-- 仅本地/联调环境加载：demo 租户与管理员，用于离线开发与联调。
-- 生产禁止执行该目录，见 application-local.yaml。

SELECT set_config('forge.tenant_id', '018f0000-0000-7000-8000-000000000001', true);

INSERT INTO cp.tenant (id, code, name, status, isolation_level, region, plan)
VALUES ('018f0000-0000-7000-8000-000000000001', 'demo', '演示租户', 'active', 'L0', 'cn-shanghai', 'standard');

INSERT INTO cp."user" (id, tenant_id, idp_subject, email, display_name, departments, clearance, status)
VALUES ('018f0000-0000-7000-8000-000000000101', '018f0000-0000-7000-8000-000000000001',
        'demo-admin', 'admin@demo.local', '演示管理员', ARRAY['platform'], 'confidential', 'active');

INSERT INTO cp.feature_flag (key, tenant_id, enabled, config)
VALUES ('app.platform.enabled', '018f0000-0000-7000-8000-000000000001', false, '{}'::jsonb),
       ('agent.debug.enabled', '018f0000-0000-7000-8000-000000000001', true, '{"note":"本地调试"}'::jsonb);
