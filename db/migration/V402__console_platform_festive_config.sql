-- 平台全站节日氛围总开关（单例行，跨所有租户与登录页生效，默认开启）
CREATE TABLE IF NOT EXISTS batch.console_festive_config (
    id          SMALLINT     PRIMARY KEY CHECK (id = 1),
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_by  VARCHAR(128) NOT NULL DEFAULT 'system',
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

INSERT INTO batch.console_festive_config (id, enabled, updated_by, updated_at)
VALUES (1, TRUE, 'system', CURRENT_TIMESTAMP)
ON CONFLICT (id) DO NOTHING;
