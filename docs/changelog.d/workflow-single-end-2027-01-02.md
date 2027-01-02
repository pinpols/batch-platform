### Changed

- 工作流强制单入口（`START`）、单出口（`END`）与显式分叉/汇聚网关拓扑契约：`batch-common` 提炼纯内存 `WorkflowTopologyValidator` 内核，统一收口 Console 保存/配置批量初始化/同步/改调度/Excel 预检与 Orchestrator 启动/恢复/跳点/重放/巡检准入，同时落实枚举白名单与历史 `TASK` 节点“存量保留、禁止新建与复制”边界。
- Orchestrator 运行推进、网关暂停恢复载荷持久化、条件表达式空值有序比较与自定义/小写 `START` 编码重放源解析全链路按 `nodeType` 对齐，全量定义准入与启用子图派发/快照读写保持一致。
- 迁移三租户严格验收覆盖包（`ta/tb/tc-coverage-example.xlsx`）、多租户测试种子（`multi-tenant-seed.sql`）与边界种子（`platform_edge_cases.sql`）至显式汇聚单终点规范。
