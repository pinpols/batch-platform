# 工程设计边界抽查（2027-01-02）

初查基线为后端 `e5bc13573`，同日复核至 `bdc28f01a`，配对控制台 `a07c84b8`。通过 Git 历史、调用方、生成契约、Mapper 与工作流进行静态核对。下列 A、B、C 均待实施，状态及责任边界以[待办总表](../plans/todo-master.md)为准。本记录不计入真实服务、压测或部署验收，不新增 2.0 准入要求。

## 可独立交付的三项清理

### A · batch-console · P2 · 审批请求多传业务字段

控制台 `GeneralApprovalsTab.vue:719–730` 解析列表行的 payloadJson，`src/api/approvals.ts:66–72` 注释称不传 compensationType 会报错。但 `src/types/api.generated.ts:10661` 无此字段，`MApprovals.vue:747` 仅传租户发起请求。[审批入口](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/ops/web/ConsoleApprovalController.java#L61)从认证上下文取操作人，[执行服务](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/application/ops/DefaultConsoleApprovalApplicationService.java#L126)从已保存审批单读取补偿类型，旧单缺值按目标推导。桌面端多维护了一份无效要求。建议收窄客户端参数，删除回传逻辑。保留服务端校验。

移动补跑面板 `src/views-mobile/components/MCatchUpPanel.vue:285–318` 仍传 operatorId。仅移除请求中的冗余值，保留确认前后的账号、租户、写入权限检查。后端 DTO 仍接受并校验可选 operatorId，实际操作人由认证决定。保留公开 DTO、OpenAPI、审批详情展示和创建补偿单时的 compensationType。

验收时对照普通单、载荷已有类型的补偿单、缺类型的历史单，断言请求无冗余键，已保存类型优先、历史单按目标推导。移动补跑覆盖同意、拒绝与切换账号取消写入。前端跑审批相关 Vitest、`npm run preflight:changed:all`，配对环境回读审批状态、操作人和执行结果。

### B · batch-worker-import · P2 · 复用就绪判定

[等待统计](../../batch-worker/import/src/main/java/io/github/pinpols/batch/worker/imports/runtime/ImportIngressScanner.java#L430)与[登记路径](../../batch-worker/import/src/main/java/io/github/pinpols/batch/worker/imports/runtime/ImportIngressScanner.java#L548)重复组合完成标记、清单和版本条件。未发现现有结果冲突。等待不能直接取登记条件的反值。

| 复核结果 | 进入登记流程 | 计入等待 |
|---|---|---|
| 协议对象、未稳定、消失或换版 | 否 | 否 |
| 当前版本有效，但缺必要完成标记、权威清单未就绪或复核变化 | 否 | 是 |
| 当前版本有效且所需标记与清单均就绪 | 是 | 否 |

表中计数以租约围栏提交成功为前提。保留准备阶段 Sidecar 读取的短路顺序，消失时移除观察、换版时重新观察。登记和扫描游标保存仍在围栏内，提交后再统计积压。租约失效时验证无登记、无游标推进、无新增等待。测试夹具应提供有效业务日期，防止无日期导致的跳过被误当作就绪判定生效。回归 `ImportIngressScannerTest`、`ImportIngressScannerPaginationTest` 及 PostgreSQL 19 / RustFS 的 `ImportIngressScannerIntegrationTest`。

### C · batch-orchestrator · P3 · 补偿遗留清理

[补偿服务](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/governance/DefaultCompensationService.java#L80)的路由表包含 WORKFLOW_NODE，类注释仍只描述六种操作。更新注释，移除已无引用的私有接口 NullableLongResolver。保留执行、追踪、冲突目标各自的适用范围与事务边界。回归 `DefaultCompensationServiceTest` 和 `CompensationDecisionPolicyTest`。

## 既有治理及条件性建议

| 范围 | 源码证据与风险 | 建议与验证 |
|---|---|---|
| 进度流，沿用 BE-ARCH-0101 | 控制台 useLivePipelineProgress.ts:20 订阅快照，[旧发布器](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/file/realtime/ConsolePipelineProgressDirtyPublisher.java#L147)已随 `#1763` 实现零订阅停查、恢复游标钳位和只读路由。 | 真实主从、降级与复制延迟验收见[收敛方案](../plans/backend-architecture-convergence-plan-2027-01-01.md)。确认无外部消费者后再评估退役旧流。 |
| Dispatch，P3 条件触发 | [调用层](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/stage/DispatchInvocationSupport.java#L72)多处判断实例 ID 是否存在，[仓储](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/infrastructure/FileDispatchRepository.java#L125)允许空 ID，[SQL](../../batch-worker/dispatch/src/main/resources/mapper/FileDispatchMapper.xml#L266)按参数加条件。`#1767` 已加固有实例重试的单调归属。无证据表明空 ID 仅来自测试。 | 下次扩展投递路径时区分绑定实例与合法无实例调用，复用已有目标对象。验证新实例接管后旧实例迟到写入影响零行，并单验无实例场景。 |
| 补偿与节点分发，已合入 | `#1764` 提取 WorkflowNodeJoinAndDispatchDecisionPolicy，`#1765` 提取 CompensationDecisionPolicy。 | 纯判定已完成，遗留清理见 C。 |
| 交付，P3 | compose-cd.yml:271、436，compose-cd-production.yml:246、318，compose-cd-rollback.yml:160 重复拼装部署目录、项目名与前端 Compose 路径，新增参数易漏应急回滚。 | 变更发布参数时统一远端入口，保留各环境审批和密钥隔离。验证晋级、自动回滚、独立回滚与旧制品兼容。 |

以上均不要求新增服务、改变数据库结构或扩大 2.0 范围。
