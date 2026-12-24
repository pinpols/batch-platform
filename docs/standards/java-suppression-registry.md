# 生产代码静态检查抑制项登记表

> 维护范围：生产 Java（`src/main/java`）中的 `@SuppressWarnings`、SpotBugs `@SuppressFBWarnings`、Sonar `//NOSONAR`，以及模块 `src/main/resources` 下 YAML 中的 IntelliJ/Qodana `noinspection`。
> 测试代码的局部 `unchecked` 等 fixture 例外不进入本表。
> 自动校验：`python3 scripts/ci/check-java-suppression-registry.py`。扫描范围为已跟踪文件加上尚未
> `git add` 的新文件（`git ls-files --cached --others --exclude-standard`），因此本地在途新增的
> suppression 在提交前就会被拦下，而不是等到提交后才暴露。
> 枚举以当前工作区实际存在的生产文件为准；已删除但仍在 Git 索引中的 Java/YAML 文件不再读取。新增未跟踪文件仍必须扫描，不能因删除旧文件而放过新抑制项。

这不是鼓励增加 suppression 的白名单。每个新增例外都必须先确认能否通过类型、结构或安全校验消除；确实不能消除时，才登记规则、模块归属、保留原因和后续移除条件。除规则登记外，CI 还按“源码路径 + 规则”核对存量计数；新增位置或增加数量会失败，不能仅凭规则已知自动放行。基线变更须在源码或评审中说明具体理由，并经人工审核后再更新。门禁覆盖的是登记范围内的出现项计数，不等同于逐个证明存量理由；逐次变更仍须审代码位置和作用域。

## 当前规则归属

| 规则 | 当前用途 | 主要归属 | 移除条件 |
|---|---|---|---|
| `unchecked`, `rawtypes` | Jackson/JSONB/Redis/动态 JSONB payload 的边界强转 | common、orchestrator、worker、SDK | 改为 typed DTO/`TypeReference`，且不改变动态扩展字段契约 |
| `PMD.NcssCount` | Excel 工作流拓扑校验的一次性图算法 | console | 拆分后仍能保持同一校验事务和中间状态可见性 |
| `deprecation` | 预留但尚未启用的 `DistributedLock` 配套切面 | common | 该预留 SPI 删除，或正式采用并移除 deprecated 标记 |

> **已清零并转为永久门禁阻断的项（2026-12-24）**：
> - **全部 Sonar `java:S*` 注解**：生产 Java 源码已实现 **0 个 `@SuppressWarnings("java:S...")`**；全部已评审例外集中维护在 [`config/quality/sonar-exclusions.tsv`](../../config/quality/sonar-exclusions.tsv)，由 `scripts/dev/sonar-scan.sh` 通过 `sonar.issue.ignore.multicriteria` 注入。
> - **`PMD.ExcessiveParameterList`**：改由 [`config/quality/pmd-ruleset.xml`](../../config/quality/pmd-ruleset.xml) 统一豁免 `ConstructorDeclaration` 与 `RecordDeclaration`。
> - **JetBrains / IDE 私有抑制与注解**：`org.jetbrains.annotations.*`、`SpringJavaInjectionPointsAutowiringInspection`、`ConfigurationProperties`、`SpringBootApplicationYaml`。
> - **混用的 `@Nullable`**：`jakarta.annotation.Nullable` 已清零，全仓统一使用 `javax.annotation.Nullable`。
>
> 以上规则均已从 `KNOWN_RULES` 移除并由 `check-java-suppression-registry.py` 直接拦截。

## 审核规则

1. suppression 必须贴近实际触发点，优先方法/局部变量，禁止为规避局部整改而加到整个类或包。
2. 安全规则（`S1313`、`S2068`、`S2077`、`S3330`、`S4502`）不得用 suppression 掩盖校验缺失；必须能在相邻代码或安全测试中找到正向守护。
3. `unchecked` 只允许出现在动态 JSON/Map/扩展字段边界；生产 API 和核心状态机不得用它掩盖 DTO 漂移。
4. 修改现有 suppression 时，必须重新跑 PMD、Spotless、受影响模块测试和本检查脚本。
5. 删除代码时同步删除对应 suppression；本阶段已移除 `DistributedLockAspect` 中无运行时用途的 `SimpleLock` 编译守卫。
6. 跨模块共享同一 `@ConfigurationProperties` 前缀时，不得在源码贴 `@SuppressWarnings("ConfigurationProperties")`；若需处理 IDE 误报，应在个人 IDE 设置中关闭，子键重叠则须合并绑定或补一致性测试（当前唯一例外见 `ConsoleReadReplicaProperties`）。
7. `unchecked` 仅可用于解析 JSON 动态对象后的边界转换；必须确认数据由 JSON 解析器构造，并在消费处完成字段类型校验。实例与分区快照当前保留 Map 结构以兼容存量参数，重试策略和派发快照只读取其已知字段。
8. YAML `noinspection` 仅允许登记的 inspection ID；必须紧邻被抑制配置，并说明 Qodana/IDE 无法解析的具体资源或边界，不得用文件级宽泛抑制隐藏其他配置问题。
9. `@SuppressFBWarnings` 的规则记为 `spotbugs:<bug-pattern>`，必须逐规则登记；SpotBugs 未登记规则默认阻断。`//NOSONAR` 会隐藏该行所有 Sonar 规则，默认禁止，不作为常规登记方式。
10. `java:S2077` 只允许对具体执行经过白名单/标识符校验的动态 SQL sink 方法局部抑制；类级抑制会遮蔽该类型中未来新增的、未经校验的 SQL sink，因此禁止。

## 复查命令

```bash
bash scripts/python.sh scripts/ci/check-java-suppression-registry.py
python3 -m unittest scripts/ci/tests/test_check_java_suppression_registry.py
python3 scripts/ci/check-java-suppression-registry.py --write-baseline  # 仅在评审批准新增例外后更新
bash scripts/python.sh scripts/ci/report-java-readability-inventory.py
./mvnw -DskipTests test-compile pmd:check spotless:check -fae -B
```
