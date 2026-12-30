# 工具链门禁与 CI 镜像稳定性修复

- **SDK 编排 E2E 预热超时**：CI 的 Docker Bake 注入 `APT_MIRROR=https://azure.archive.ubuntu.com`，避开 GitHub Runner 访问阿里云镜像卡住 `apt-get update`；Dockerfile 的 APT 操作增加 30 秒超时上限，避免单层挂起耗尽 30 分钟任务超时。
- **双仓 Node 版本对齐门禁**：`check-sdk-runtime-alignment.py` 支持 `--frontend-root` 与 `--require-frontend`；PR Gate 与 Full Gate 显式传入 CI 检出目录 `batch-console-frontend` 并要求存在，缺检出或前端补丁漂移均失败。
- **平台工具链对齐**：Maven Docker 构建镜像对齐 Wrapper 升至 `maven:3.10.0-eclipse-temurin-25`（固定多架构 digest）；Rust 仓库基线升至 `1.101.0`，SDK 核心 `1.85` MSRV 与适配器 `1.88+` 最低兼容测试保留。
- **运行时文档同步**：运行时兼容约束与设计技术栈表更新为 Spring Boot `4.2.1`、Maven Docker `3.10.0`。
