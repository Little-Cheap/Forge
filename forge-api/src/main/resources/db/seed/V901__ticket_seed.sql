-- P1 工单闭环本地联调身份：仅用于验证指派与处理，不代表真实业务数据。
-- 单独新增 V901，避免修改已执行的 V900 导致 Flyway checksum 校验失败。

SELECT set_config('forge.tenant_id', '018f0000-0000-7000-8000-000000000001', true);

INSERT INTO cp."user" (id, tenant_id, idp_subject, email, display_name, departments, clearance, status)
VALUES
    ('018f0000-0000-7000-8000-000000000102', '018f0000-0000-7000-8000-000000000001',
     'demo-agent', 'agent@demo.local', '演示坐席', ARRAY['service'], 'internal', 'active'),
    ('018f0000-0000-7000-8000-000000000103', '018f0000-0000-7000-8000-000000000001',
     'demo-employee', 'employee@demo.local', '演示员工', ARRAY['hr'], 'internal', 'active'),
    ('018f0000-0000-7000-8000-000000000104', '018f0000-0000-7000-8000-000000000001',
     'demo-agent-2', 'agent2@demo.local', '演示坐席乙', ARRAY['service'], 'internal', 'active')
ON CONFLICT (id) DO NOTHING;
