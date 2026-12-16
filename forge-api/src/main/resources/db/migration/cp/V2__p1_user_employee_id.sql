-- P1 飞书渠道身份映射：平台用户工号。
-- 匹配优先级见 docs/product/04-v1-detailed-design.md 第 5.4 节：工号 > 企业邮箱 > 手机号。
-- cp."user".phone 已在 P0 基线中定义，这里只补工号与其租户内唯一约束。

ALTER TABLE cp."user" ADD COLUMN employee_id text;
CREATE UNIQUE INDEX ux_user_employee_id ON cp."user"(tenant_id, employee_id)
    WHERE employee_id IS NOT NULL;
