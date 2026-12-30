# JVM 调优 与 性能 / 堆栈分析

生产 JDK 25 LTS + Spring Boot 4 环境的 JVM 参数推荐 + 排障工具链 + 应急 SOP。本文档分 3 段:

- **§1 参数**:统一基础 + 按模块分档,直接抄进 Helm values
- **§2 工具**:profiling / 排障 toolkit + 装方式
- **§3 SOP**:5 类生产症状的应急取证流程

> 配套 `helm/values-prod.yaml` 的 `javaOpts` / 各模块 `javaOpts` override(模板见 §1 末尾)。

---

## §1 JVM 参数

### 1.1 统一基础(所有模块都加)

```
# === Container + 内存边界 ===
-XX:+UseContainerSupport
-XX:MaxRAMPercentage=70.0          # 留 30% 给 native(Netty / Kafka / MinIO 大头)
-XX:InitialRAMPercentage=50.0      # 默认保守 50% 控启动内存峰值；压测验证稳态容器余量后可按需提至 70%
-XX:MaxDirectMemorySize=512m       # Netty / Kafka direct buffer 上限,不设会无界,超过 cgroup
-XX:NativeMemoryTracking=summary   # 出 OOM 用 jcmd NMT summary 看 off-heap
-XX:MaxMetaspaceSize=256m          # 防元空间无限增

# === OOM 留证据(必须) ===
-XX:+HeapDumpOnOutOfMemoryError
-XX:HeapDumpPath=/var/log/app/heap-dump-%p-%t.hprof   # %p=pid %t=ts,不覆盖
-XX:+ExitOnOutOfMemoryError                            # OOM 直接退出,让 K8s 重启,不留僵尸

# === GC log(永久留,出问题不依赖 metrics)===
-Xlog:gc*=info,gc+age=trace,safepoint=info:file=/var/log/app/gc-%t.log:time,uptime,level,tags:filecount=10,filesize=50M

# === JIT / String / 对象头优化 ===
-XX:+UseStringDeduplication        # G1 配 80%+ Spring app String 重复,省 5-15% heap
-XX:+UseCompactObjectHeaders       # JDK 25 JEP 519 正式特性:对象头 12-16B → 8B,省 10-20% heap（兼容 G1/ZGC,可单点移除回退）

# === 时区 / 编码硬约束(对齐 docs/agent-baseline.md)===
-Duser.timezone=UTC
-Dfile.encoding=UTF-8
-Dsun.jnu.encoding=UTF-8

# === JFR 持续 in-flight(几乎零开销,出事故能 dump 最后 10 分钟)===
-XX:StartFlightRecording=name=continuous,settings=profile,maxsize=256m,maxage=10m,dumponexit=true,filename=/var/log/app/jfr-exit.jfr

# === JDK 25 native access ===
--enable-native-access=ALL-UNNAMED
```

### 1.2 按模块分档

公共 `javaOpts` 不选择垃圾收集器，每个服务在 `javaOptsExtra` 中恰好选择一种。
普通服务显式选择 G1，Orchestrator 选择 ZGC。不能依赖 JDK 自动选择：容器 CPU
或内存限制较小时，JDK 25 可能自动改用 Serial GC。禁止在公共参数启用 G1 后再为
单个服务追加 ZGC，否则 JVM 会因同时选择多个垃圾收集器而拒绝启动。

| 模块 | heap | GC | direct mem | 备注 |
|---|---|---|---|---|
| `batch-trigger` | 256-512M | G1(显式) | 默认 512M | 轻量 I/O,默认够 |
| `batch-orchestrator` | 1-2G | **ZGC（JDK 25 默认且唯一分代 ZGC）** | 默认 512M | 状态机大量短命对象,需要 sub-ms pause；不再传已移除的 `-XX:+ZGenerational` |
| `batch-worker-{import,export,process,dispatch}` | 1-2G | G1(显式) | **1G** | 大文件流,direct 要扩 |
| `batch-worker-atomic` | 512M-1G | G1(显式) | 默认 512M | 短任务为主；按 HTTP 响应上限和 SQL 并发定容，保持独立安全隔离 |
| `batch-console-api` | 768M-1.5G | G1(显式) | 默认 512M | HTTP + SSE,中等 |

**Orchestrator 用 ZGC 的判断依据**:状态机 transition 链路每次生成大量短命对象(event / record / DTO),G1 容易 promote 到 old gen 触发 200ms+ Stop-the-world。JDK 24（JEP 490）移除非分代模式后，JDK 25 中 `-XX:+UseZGC` 即唯一且默认的分代 ZGC，在 1-2G heap 上 pause < 1ms,代价是吞吐 -10% 但**调度延迟换比 10% CPU 值**。禁止继续传入 `-XX:+ZGenerational`（JDK 25 会打印废弃忽略警告，由 `check-production-overlay-safety.py` 拦截）。

**Worker direct 扩到 1G 的判断依据**:Worker 通过 MinIO SDK(Netty)上传/下载,导出可能并发 4-8 个 1-300MB 文件。Direct buffer 用 `okhttp` 的 pool 复用,峰值 ~600-800MB。

### 1.3 Helm values 模板

```yaml
# helm/values-prod.yaml 顶层默认
javaOpts: >-
  -XX:+UseContainerSupport
  -XX:MaxRAMPercentage=70.0
  -XX:InitialRAMPercentage=50.0
  -XX:MaxDirectMemorySize=512m
  -XX:NativeMemoryTracking=summary
  -XX:MaxMetaspaceSize=256m
  -XX:+HeapDumpOnOutOfMemoryError
  -XX:HeapDumpPath=/var/log/app/heap-dump-%p-%t.hprof
  -XX:+ExitOnOutOfMemoryError
  -Xlog:gc*=info,gc+age=trace,safepoint=info:file=/var/log/app/gc-%t.log:time,uptime,level,tags:filecount=10,filesize=50M
  -XX:+UseStringDeduplication
  -XX:+UseCompactObjectHeaders
  -Duser.timezone=UTC -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8
  -XX:StartFlightRecording=name=continuous,settings=profile,maxsize=256m,maxage=10m,dumponexit=true,filename=/var/log/app/jfr-exit.jfr
  --enable-native-access=ALL-UNNAMED
  -Dspring.profiles.active=prod

# 每模块 override 位于 helm/batch-platform/values.yaml 的顶层模块节点；
# 生产 overlay 未覆盖时会继承这些值。
consoleApi:
  javaOptsExtra: "-XX:+UseG1GC"
orchestrator:
  javaOptsExtra: "-XX:+UseZGC"
workerImport:
  javaOptsExtra: "-XX:+UseG1GC -XX:MaxDirectMemorySize=1g"
workerExport:
  javaOptsExtra: "-XX:+UseG1GC -XX:MaxDirectMemorySize=1g"
workerProcess:
  javaOptsExtra: "-XX:+UseG1GC -XX:MaxDirectMemorySize=1g"
workerDispatch:
  javaOptsExtra: "-XX:+UseG1GC -XX:MaxDirectMemorySize=1g"
```

> 容器入口按 `JAVA_OPTS`、`JAVA_OPTS_EXTRA` 的顺序拼接参数；GC 选择不能依赖参数
> 顺序覆盖。`scripts/ci/check-production-overlay-safety.py` 会检查每个最终服务配置恰好
> 选择一种 GC，并拒绝公共层 GC 和服务层 GC 冲突。

### 1.4 Spring Boot 4 / JDK 25 新机制

**Compact Object Headers（JEP 519）**：
- 已在 Helm 公共 `javaOpts` 与 Compose 默认参数启用 `-XX:+UseCompactObjectHeaders`；JDK 25 已转正无需实验开关，可与 G1GC / ZGC 组合使用，出现异常时移除该单参即可回退。

**Scoped Values（JEP 506）**：
- `RlsTenantContextHolder.runWithTenant(...)` 与 `batch-console-api` 的 `RoutingHints` / `RouteToPrimaryAspect` 均已升级为不可变 `ScopedValue` 词法作用域绑定，消除遗漏清理导致的上下文泄漏，并为 Console API 虚拟线程灰度铺平路径。

**Virtual threads(Project Loom + JEP 491)**：
- JDK 24/25（JEP 491）已消除 `synchronized` 对虚拟线程的载体线程 pinning；Console API 已提供 `BATCH_CONSOLE_VIRTUAL_THREADS_ENABLED` 实验开关，默认仍保持关闭，待 A/B 压测证明 p95/p99、Hikari 等待和 SSE 稳定性均不退化后按环境灰度开启。
- worker / orchestrator 不接该开关：Kafka client、JDBC 与本地执行池仍受连接池、信号量与 pre-claim 背压约束，不能用虚拟线程绕过容量上限。

**AOT Cache（JEP 514/515，取代旧版手动 AppCDS）**：启动快 30-50%
```bash
# JDK 25 单步训练生成 AOT Cache（本地 start-all.sh / restart.sh 传 SKIP_AOT=0 启用）
-XX:AOTCacheOutput=/var/cache/app/app.aot
# 后续启动安全加载（AOTMode=auto 在 GC/对象头等参数变化时自动降级，不阻断启动）
-XX:AOTMode=auto -XX:AOTCache=/var/cache/app/app.aot
```

> 容器入口 `deploy/docker/entrypoint.sh` 会自动探测镜像内 `/app/app.aot` 或外部挂载的 `/var/cache/app/app.aot`（可通过 `BATCH_AOT_CACHE_FILE` 自定义、`BATCH_AOT_CACHE_ENABLED=false` 关闭）并自动注入 `-XX:AOTMode=auto -XX:AOTCache=<file>`（参数不匹配时自动降级正常启动）。生产 `.aot` 必须在独立预发/训练环境完成训练并核验进程退出码 `0` 后再挂载，禁止在镜像构建阶段注入生产凭据或跳过启动校验。

---

## §2 工具链

### 2.1 必装(生产容器内 / sidecar)

| 工具 | 角色 | 装方式 |
|---|---|---|
| **JDK 自带**:`jcmd` / `jstack` / `jmap` / `jstat` | 标准诊断 | JDK 自带,容器内有 java 就有 |
| **async-profiler** | 火焰图(CPU / Alloc / Lock) | `wget` 二进制,生产容器或 sidecar 都行,~5MB |
| **JFR** + **JDK Mission Control** | 持续录制 + 离线分析 | JFR 已在 §1.1 启用;JMC 装本地解析 dump |
| **arthas** | 在线热诊断(trace / watch / monitor) | `wget arthas-boot.jar`,attach 即用 |

### 2.2 离线分析

| 工具 | 看什么 |
|---|---|
| **Eclipse MAT** | heap dump → dominator tree / leak suspect / OQL |
| **gceasy.io** | GC log → throughput / pause / promotion failure(免费 web 工具)|
| **JDK Mission Control (JMC)** | JFR file → GC / Lock / IO / Method profiling |
| **Grafana**(你已有) | Prometheus 长期趋势 + Tempo trace 链 |

### 2.3 工具用法速查

```bash
# === jcmd:JDK 标准多功能诊断(永远先试这个)===
jcmd <pid> help                                    # 列所有支持的命令
jcmd <pid> VM.native_memory summary                # off-heap 分布
jcmd <pid> VM.native_memory summary.diff           # vs 上次 baseline 的 diff
jcmd <pid> VM.native_memory baseline               # 打 baseline
jcmd <pid> GC.heap_info                            # heap 内存分区
jcmd <pid> GC.class_histogram                       # heap histogram:按类统计实例数/字节,定位内存大户(等价 jmap -histo)
jcmd <pid> Thread.print                            # 等价 jstack
jcmd <pid> JFR.start name=adhoc duration=120s filename=/tmp/adhoc.jfr  # ad-hoc 录制
jcmd <pid> JFR.dump name=continuous filename=/tmp/now.jfr              # 从 §1.1 持续录制里 dump

# === JFR Method Timing & Tracing（JDK 25 JEP 520 已正式可用） ===
jcmd <pid> help JFR.start                                              # 查看本机支持的 filter 写法
jcmd <pid> JFR.start name=mt jdk.MethodTiming#filter=io.github.pinpols.batch.<Class>::<method>
jcmd <pid> JFR.dump name=mt filename=/tmp/method-timing.jfr            # 用 JMC 打开看每方法累计耗时/调用次数
jcmd <pid> JFR.start name=adhoc settings=profile duration=120s filename=/tmp/adhoc.jfr  # 常规全量 profile 录制

# === async-profiler:CPU / Alloc / Lock 火焰图 ===
./profiler.sh -d 60 -f /tmp/cpu.html <pid>                  # 60s CPU 火焰图(HTML)
./profiler.sh -e alloc -d 60 -f /tmp/alloc.html <pid>       # 内存分配火焰图
./profiler.sh -e lock -d 60 -f /tmp/lock.html <pid>         # 锁竞争火焰图
./profiler.sh -e wall -d 60 -f /tmp/wall.html <pid>         # wall-clock(包含 sleep / IO 等待)

# === arthas:热诊断不重启 ===
java -jar arthas-boot.jar <pid>
> dashboard                                                  # 实时 CPU / 内存 / 线程
> thread -b                                                  # 找死锁
> trace io.github.pinpols.batch.Foo doBar                          # 实时看方法耗时分布
> watch io.github.pinpols.batch.Foo doBar "{params, returnObj, throwExp}" -x 3  # 看入参 / 返回
> monitor -c 5 io.github.pinpols.batch.Foo doBar                   # 每 5s 输出方法 QPS / 平均耗时

# === 三连击 thread dump(死锁 / 卡顿)===
for i in 1 2 3; do jstack <pid> > /tmp/td-$i.txt; sleep 30; done
# 三次对比,所有 dump 里 stack 没动 = 真卡(死锁 / 无限循环 / 阻塞 IO)

# === 一键打包诊断证据(发事故 issue 用)===
jcmd <pid> VM.system_properties > /tmp/sysprops.txt
jcmd <pid> VM.flags > /tmp/flags.txt
jcmd <pid> Thread.print > /tmp/threads.txt
jcmd <pid> GC.heap_info > /tmp/heap.txt
jcmd <pid> GC.class_histogram > /tmp/histo.txt
jcmd <pid> VM.native_memory summary > /tmp/nmt.txt
jcmd <pid> JFR.dump name=continuous filename=/tmp/jfr.jfr
tar czf /tmp/diag-$(date +%s).tar.gz /tmp/{sysprops,flags,threads,heap,histo,nmt}.txt /tmp/jfr.jfr /var/log/app/gc-*.log
```

---

## §3 应急 SOP

按症状映射,**先取证再分析**。所有命令默认在容器内 `kubectl exec` 执行;权限不够走 sidecar。

### 3.1 Pod CPU 100%

```
1. top -H -p <pid>                              # 看哪个 thread 高 CPU,记 native tid(nid)
2. printf '%x\n' <nid>                          # 转 hex
3. jstack <pid> | grep -A 30 <hex_nid>          # 看是哪个 Java 方法
4. async-profiler 60s CPU 火焰图               # ./profiler.sh -d 60 -f cpu.html <pid>
5. 拿火焰图找占比 > 20% 的方法栈
```

**常见根因**:hot path 写日志(`log.info` 在循环)/ GC(看 gc log 是否高频)/ JIT thrash(C2 反编译循环)/ 序列化器(Jackson 反射)。

### 3.2 Pod OOMKilled

```
1. heap dump 已自动生成在 /var/log/app/(§1.1 配置)
2. kubectl cp pod:/var/log/app/heap-dump-*.hprof ./   # 拉本地
3. jcmd <pid> VM.native_memory summary | grep -E "Total|Java Heap|Class|Code|Direct" > nmt.txt
4. dmesg | grep -i oom                                # 看 cgroup OOM kill 时间
5. MAT 打开 hprof:Leak Suspects → Dominator Tree
```

**判 heap OOM vs native OOM**:
- 看 `dmesg`:`Killed process X (java) total-vm:Y` Y 远大于 -Xmx → native 涨(NMT diff 找)
- heap dump 文件大小 ~ 接近 -Xmx → heap OOM(MAT 看 retained heap)

**常见 native OOM**:Netty direct(增 `MaxDirectMemorySize`)/ Code Cache(`-XX:ReservedCodeCacheSize=256m`)/ Metaspace(`-XX:MaxMetaspaceSize`,已配)/ Thread stack 过多(`-Xss`)

### 3.3 慢请求(P99 飙升)

```
1. Grafana → Tempo:找慢 trace,看 span 链(哪段慢,DB / RPC / 自身)
2. 锁定方法后:
   arthas attach → watch <class> <method> "{params, returnObj, #cost}" -x 3 -n 20
3. async-profiler wall-clock 模式 60s
   ./profiler.sh -e wall -d 60 -f wall.html <pid>
   (wall 含 IO 等待,比 CPU 模式更适合"慢"问题)
4. 看 DB 慢查询:postgres slow log + pg_stat_statements
```

**常见根因**:N+1 query / 锁等待(看 wall 火焰图的 `parkNanos` 栈)/ Connection pool 干涸(jcmd Thread.print 看大量 `WAITING (parking)` 在 HikariCP)/ GC pause

### 3.4 GC pause 长 / 抖动

```
1. /var/log/app/gc-*.log 上传到 gceasy.io 或本地 Mission Control
2. 看指标:
   - Throughput < 95% → GC 太频繁
   - Pause p99 > 200ms(G1)/ 50ms(ZGC)→ 异常
   - Promotion failure / Concurrent mode failure → old gen 撑不住
   - Humongous allocation → 大对象直接进 old(看分配栈用 async-profiler -e alloc)
3. heap dump → MAT 看 old gen 占比最大对象
```

**常见根因**:堆设小了 / String 重复(开 `UseStringDeduplication`,已加)/ 缓存无界增长(看 dominator)

### 3.5 线程池打满 / 死锁

```
1. 三连击 thread dump
   for i in 1 2 3; do jcmd <pid> Thread.print > td-$i.txt; sleep 30; done
2. 三个 dump 里 stack 完全没动的 thread = 真卡 / 死锁
3. 直接看 dump 里的 deadlock report(JDK 自动检测 monitor / synchronized 死锁)
4. 复杂的 ReentrantLock / Semaphore 死锁:async-profiler -e lock 火焰图
   ./profiler.sh -e lock -d 60 -f lock.html <pid>
```

**常见根因**:`ExecutorService` 没设拒绝策略 / 阻塞队列无界 / Hikari pool size 比 worker 并发小 / arthas `thread -b` 直接列死锁

---

## §4 落地检查清单

- [x] Helm values 已按模块提供 `javaOptsExtra`;生产 overlay 复用同一 Chart 配置结构。
- [x] Chart 以 `JAVA_OPTS` + `JAVA_OPTS_EXTRA` 两层注入,由统一 JVM 启动入口组合,避免 ConfigMap 与 Deployment 相互覆盖。
- [x] 所有应用 workload 均通过共享 helper 挂载带 `sizeLimit` 的 `/var/log/app` `emptyDir`,覆盖 heap dump / GC log / JFR。
- [x] 运行镜像不内置 async-profiler；按需使用受控临时容器/诊断镜像,避免扩大生产镜像和 native 工具攻击面。
- [x] Console API 提供默认关闭的虚拟线程实验开关；生产启用仍需 A/B 性能报告
- [x] `docs/runbook/jvm-tuning-and-profiling.md` 已加入 `docs/runbook/README.md` 索引

---

## 关联文档

- [pg-session-tuning.md](./pg-session-tuning.md) — DB 侧超时
- [observability-stack.md](./observability-stack.md) — Prometheus / Tempo / Loki 部署
- [autoscaling-strategy.md](./autoscaling-strategy.md) — K8s HPA / VPA(memory request / limit 跟 JVM 参数配套)
- [ci.md](./ci.md) — CI 流水线(pr-gate / full-ci-gate)
