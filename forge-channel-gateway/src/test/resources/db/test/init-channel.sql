-- 渠道集成测试初始化：独立角色与 ch schema，避免测试使用超级用户绕过 RLS。
CREATE ROLE forge_channel_test LOGIN PASSWORD 'forge_channel_test';
CREATE SCHEMA ch AUTHORIZATION forge_channel_test;
GRANT ALL ON SCHEMA ch TO forge_channel_test;
