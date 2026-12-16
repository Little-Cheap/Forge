-- 仅本地/联调：真实登录与 RBAC 种子账号。
-- 统一本地密码：Forge@12345（BCrypt），生产不加载 db/seed 目录。
SELECT set_config('forge.tenant_id', '018f0000-0000-7000-8000-000000000001', true);

INSERT INTO cp.tenant_directory (code, tenant_id, status)
VALUES ('demo', '018f0000-0000-7000-8000-000000000001', 'active')
ON CONFLICT (code) DO NOTHING;

INSERT INTO cp."user" (id, tenant_id, idp_subject, email, display_name, departments, clearance, status)
VALUES ('018f0000-0000-7000-8000-000000000105', '018f0000-0000-7000-8000-000000000001',
        'demo-approver-2', 'agent3@demo.local', '演示审批人乙', ARRAY['compliance'], 'internal', 'active')
ON CONFLICT (id) DO NOTHING;

UPDATE cp."user"
   SET password_hash = '$2b$10$5Ypeiu1D0NvBVk/FqOHAmOmkYItCB/g62gdL7IFt0QwIWiTQSqHPO',
       password_updated_at = now()
 WHERE id IN ('018f0000-0000-7000-8000-000000000101',
              '018f0000-0000-7000-8000-000000000102',
              '018f0000-0000-7000-8000-000000000103',
              '018f0000-0000-7000-8000-000000000104',
              '018f0000-0000-7000-8000-000000000105');

INSERT INTO cp.role (id, tenant_id, key, name, builtin)
VALUES
    ('018f0000-0000-7000-8000-000000000305', '018f0000-0000-7000-8000-000000000001',
     'tenant_owner', '租户所有者', true),
    ('018f0000-0000-7000-8000-000000000306', '018f0000-0000-7000-8000-000000000001',
     'agent_developer', 'Agent 开发者', true),
    ('018f0000-0000-7000-8000-000000000307', '018f0000-0000-7000-8000-000000000001',
     'tool_admin', '工具管理员', true),
    ('018f0000-0000-7000-8000-000000000308', '018f0000-0000-7000-8000-000000000001',
     'approver', '审批人', true),
    ('018f0000-0000-7000-8000-000000000309', '018f0000-0000-7000-8000-000000000001',
     'service_agent', '服务坐席', true),
    ('018f0000-0000-7000-8000-000000000310', '018f0000-0000-7000-8000-000000000001',
     'auditor', '审计员', true)
ON CONFLICT (id) DO NOTHING;

INSERT INTO cp.role_binding (id, tenant_id, subject_type, subject_id, role_id, scope_type)
VALUES
    ('018f0000-0000-7000-8000-000000000406', '018f0000-0000-7000-8000-000000000001',
     'user', '018f0000-0000-7000-8000-000000000101',
     '018f0000-0000-7000-8000-000000000305', 'tenant'),
    ('018f0000-0000-7000-8000-000000000407', '018f0000-0000-7000-8000-000000000001',
     'user', '018f0000-0000-7000-8000-000000000101',
     '018f0000-0000-7000-8000-000000000306', 'tenant'),
    ('018f0000-0000-7000-8000-000000000408', '018f0000-0000-7000-8000-000000000001',
     'user', '018f0000-0000-7000-8000-000000000101',
     '018f0000-0000-7000-8000-000000000307', 'tenant'),
    ('018f0000-0000-7000-8000-000000000409', '018f0000-0000-7000-8000-000000000001',
     'user', '018f0000-0000-7000-8000-000000000102',
     '018f0000-0000-7000-8000-000000000309', 'tenant'),
    ('018f0000-0000-7000-8000-000000000410', '018f0000-0000-7000-8000-000000000001',
     'user', '018f0000-0000-7000-8000-000000000104',
     '018f0000-0000-7000-8000-000000000308', 'tenant'),
    ('018f0000-0000-7000-8000-000000000411', '018f0000-0000-7000-8000-000000000001',
     'user', '018f0000-0000-7000-8000-000000000105',
     '018f0000-0000-7000-8000-000000000308', 'tenant')
ON CONFLICT (id) DO NOTHING;

-- 第二个租户：用于跨租户拒绝与租户解析验证。
SELECT set_config('forge.tenant_id', '018f0000-0000-7000-8000-0000000000ff', true);

INSERT INTO cp.tenant (id, code, name, status, isolation_level, region, plan)
VALUES ('018f0000-0000-7000-8000-0000000000ff', 'other', '其他租户', 'active', 'L0', 'cn-shanghai', 'standard')
ON CONFLICT (id) DO NOTHING;

INSERT INTO cp.tenant_directory (code, tenant_id, status)
VALUES ('other', '018f0000-0000-7000-8000-0000000000ff', 'active')
ON CONFLICT (code) DO NOTHING;

INSERT INTO cp."user" (id, tenant_id, idp_subject, email, display_name, departments, clearance, status)
VALUES ('018f0000-0000-7000-8000-000000000201', '018f0000-0000-7000-8000-0000000000ff',
        'other-member', 'member@other.local', '其他租户成员', ARRAY['general'], 'internal', 'active')
ON CONFLICT (id) DO NOTHING;

UPDATE cp."user"
   SET password_hash = '$2b$10$5Ypeiu1D0NvBVk/FqOHAmOmkYItCB/g62gdL7IFt0QwIWiTQSqHPO',
       password_updated_at = now()
 WHERE id = '018f0000-0000-7000-8000-000000000201';

INSERT INTO cp.role (id, tenant_id, key, name, builtin)
VALUES ('018f0000-0000-7000-8000-000000000311', '018f0000-0000-7000-8000-0000000000ff',
        'member', '普通成员', true)
ON CONFLICT (id) DO NOTHING;

INSERT INTO cp.role_binding (id, tenant_id, subject_type, subject_id, role_id, scope_type)
VALUES ('018f0000-0000-7000-8000-000000000412', '018f0000-0000-7000-8000-0000000000ff',
        'user', '018f0000-0000-7000-8000-000000000201',
        '018f0000-0000-7000-8000-000000000311', 'tenant')
ON CONFLICT (id) DO NOTHING;
