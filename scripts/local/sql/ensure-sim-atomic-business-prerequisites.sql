-- 供 sim-harness.sh 在 batch_business 库准备 atomic stored-proc 示例过程。
-- 原子 SQL / stored-proc 执行器已改为只连业务库 atomicBusinessDataSource，不再使用平台库 batch schema。
CREATE SCHEMA IF NOT EXISTS batch;

CREATE OR REPLACE PROCEDURE batch.refresh_metrics()
LANGUAGE plpgsql AS $$
BEGIN
    -- demo:真实部署可在此刷新指标物化视图;sim 下仅验证 stored-proc 链路 CALL 成功。
    PERFORM 1;
END;
$$;
