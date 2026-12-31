-- ShedLock：在 Flyway 跑完前若已有调度访问库，可避免 relation "batch.shedlock" does not exist。
-- 与 db/migration/V2__platform_schemas_extensions_and_quartz.sql / batch-common 定义对齐（IF NOT EXISTS 可重复执行）。

CREATE TABLE IF NOT EXISTS batch.shedlock (
    name        VARCHAR(64)  NOT NULL,
    lock_until  TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    locked_at   TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    locked_by   VARCHAR(255) NOT NULL,
    CONSTRAINT pk_shedlock PRIMARY KEY (name)
);
