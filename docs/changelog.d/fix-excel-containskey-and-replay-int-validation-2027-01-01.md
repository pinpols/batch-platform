### Fixed

- 修复 `InMemoryTenantConfigExcelStore` 在 `issuePreviewSnapshot` 与 `replaceSession` 中误用 `ConcurrentHashMap.contains(uploadToken)`（检查 value 而非 key）导致的并发 apply 期间会话/预览版本被覆写缺陷，统一改为 `containsKey(uploadToken)`。
- 收紧 `WorkflowRunReplaySnapshotResolver` 的数值解析，拒绝浮点截断（如 `81.9`、`4.5`）、整型溢出（如超出 `Integer.MAX_VALUE`）及非整数类型的非空快照字段，避免静默截断后继续回放。
