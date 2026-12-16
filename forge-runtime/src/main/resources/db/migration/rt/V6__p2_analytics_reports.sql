-- P2 报表与看板：兜底标记、报表定时任务与执行记录。
-- 指标一律从 rt.session / rt.session_message / rt.ticket 现算，不落汇总表，避免口径漂移。
-- 报表定义（模板）在代码内维护；租户可配置的是定时任务与参数，均启用 FORCE RLS。

SET TIME ZONE 'UTC';

-- 兜底标记：P1 只把兜底答案写进消息内容，无法区分「无命中」与普通低置信回答。
-- 这里补列并回填历史数据：assistant 消息没有引用即为检索无命中兜底（与 AskService 逻辑一致）。
ALTER TABLE rt.session_message
    ADD COLUMN fallback boolean NOT NULL DEFAULT false;
UPDATE rt.session_message
   SET fallback = true
 WHERE role = 'assistant'
   AND jsonb_array_length(citations) = 0;

CREATE INDEX ix_session_message_tenant_time
    ON rt.session_message(tenant_id, created_at DESC);
CREATE INDEX ix_session_message_fallback
    ON rt.session_message(tenant_id, created_at DESC)
    WHERE role = 'assistant' AND fallback;
CREATE INDEX ix_ticket_tenant_created
    ON rt.ticket(tenant_id, created_at DESC);

CREATE TABLE rt.report_schedule (
    id            uuid PRIMARY KEY,
    tenant_id     uuid NOT NULL,
    name          text NOT NULL,
    template_key  text NOT NULL,
    params        jsonb NOT NULL DEFAULT '{}'::jsonb,
    frequency     text NOT NULL CHECK (frequency IN ('daily','weekly')),
    day_of_week   int CHECK (day_of_week BETWEEN 1 AND 7),
    hour_of_day   int NOT NULL CHECK (hour_of_day BETWEEN 0 AND 23),
    timezone      text NOT NULL DEFAULT 'Asia/Shanghai',
    recipients    jsonb NOT NULL DEFAULT '[]'::jsonb,
    enabled       boolean NOT NULL DEFAULT true,
    next_run_at   timestamptz NOT NULL,
    last_run_at   timestamptz,
    last_status   text,
    last_error    text,
    created_by    uuid,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    deleted_at    timestamptz,
    CONSTRAINT ck_report_schedule_weekly_day
        CHECK (frequency <> 'weekly' OR day_of_week IS NOT NULL)
);
CREATE UNIQUE INDEX ux_report_schedule_name
    ON rt.report_schedule(tenant_id, lower(name))
    WHERE deleted_at IS NULL;
CREATE INDEX ix_report_schedule_due
    ON rt.report_schedule(tenant_id, next_run_at)
    WHERE enabled AND deleted_at IS NULL;

CREATE TABLE rt.report_run (
    id             uuid PRIMARY KEY,
    tenant_id      uuid NOT NULL,
    schedule_id    uuid REFERENCES rt.report_schedule(id),
    template_key   text NOT NULL,
    params         jsonb NOT NULL DEFAULT '{}'::jsonb,
    period_start   timestamptz NOT NULL,
    period_end     timestamptz NOT NULL,
    status         text NOT NULL DEFAULT 'pending'
                   CHECK (status IN ('pending','running','succeeded','failed')),
    attempt        int NOT NULL DEFAULT 0,
    max_attempts   int NOT NULL DEFAULT 3,
    next_retry_at  timestamptz,
    row_count      int,
    summary        jsonb,
    error          text,
    started_at     timestamptz,
    finished_at    timestamptz,
    created_at     timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_report_run_due
    ON rt.report_run(tenant_id, next_retry_at, created_at)
    WHERE status IN ('pending','failed');
CREATE INDEX ix_report_run_schedule
    ON rt.report_run(tenant_id, schedule_id, created_at DESC);
CREATE INDEX ix_report_run_created
    ON rt.report_run(tenant_id, created_at DESC);

DO $$
DECLARE
    target record;
BEGIN
    FOR target IN
        SELECT c.table_name
          FROM information_schema.columns c
          JOIN information_schema.tables t
            ON t.table_schema = c.table_schema
           AND t.table_name = c.table_name
           AND t.table_type = 'BASE TABLE'
         WHERE c.table_schema = 'rt'
           AND c.table_name IN ('report_schedule', 'report_run')
           AND c.column_name = 'tenant_id'
    LOOP
        EXECUTE format('ALTER TABLE rt.%I ENABLE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('ALTER TABLE rt.%I FORCE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('DROP POLICY IF EXISTS tenant_isolation ON rt.%I', target.table_name);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON rt.%I USING (tenant_id = current_setting(''forge.tenant_id'', true)::uuid) WITH CHECK (tenant_id = current_setting(''forge.tenant_id'', true)::uuid)',
            target.table_name);
    END LOOP;
END
$$;
