# Security Policy

## Supported Versions

Security fixes are applied to the current main development line.

## Implemented Security Features

以下安全防护措施已在当前代码库中落地：

### 路径遍历防护
- **`FilesystemObjectStore`**（`batch-common`）：`resolveKey` / `resolveBucketRoot` 拒绝空白、绝对路径前缀 `/` 与 `..` 遍历序列，路径规范化后强制校验位于 `root/<bucket>/` 沙箱目录内并拦截符号链接逃逸（`rejectSymlinkPath`）。
- **`DispatchFileContentResolver`**（`batch-worker/dispatch`）：本地文件流打开前拒绝空白路径与 `..` 路径遍历序列，并经 `.toAbsolutePath().normalize()` 规范化。
- **`RemoteFilesystemDispatchSupport`**（`batch-worker/dispatch`）：NAS 派发目录经 `.toAbsolutePath().normalize()` + `toRealPath()` 解析符号链接；配置 `batch.worker.dispatch.runtime.nas-sandbox-root` 时强制真实路径落在沙箱根目录内。

### 传输安全
- **SFTP StrictHostKeyChecking**（`SftpDispatchChannelAdapter`）：默认启用主机密钥验证（`yes`），可通过渠道配置中的 `sftp_strict_host_key_checking=no` 显式关闭（会输出 WARN 日志）。生产环境应提供 `sftp_known_hosts_path`。

### XML 安全
- **XXE 防护**（`ParseStep`）：已设置 `ACCESS_EXTERNAL_DTD=` 和 `ACCESS_EXTERNAL_SCHEMA=`，禁止外部 DTD / Schema 解析，防止 XML 外部实体注入。

### 幂等与事务安全
- **`DatabaseIdempotencyGuard`**：全局幂等层，通过数据库唯一约束防止并发重复执行（V38 `idempotency_record` 表）。
- **`TaskDispatchOutboxService`**：所有写入方法标注 `@Transactional(propagation = MANDATORY)`，强制在外部事务内运行，防止非事务上下文下的孤立 Outbox 写入。

### 死信队列
- **`DeadLetterPublisher`**（`batch-worker-core`）：任务执行异常时写入 `batch.task.dead-letter` Topic，错误信息截断至 2000 字符，Kafka 发送异常静默吞噬，不影响主链路。

### 访问控制与脱敏
- **`ConsoleTenantGuard`**：控制台 API 请求强制租户隔离，跨租户请求直接 403。
- **`ConsoleAiPromptGuard`**（AI Gateway）：AI 提示词请求的内容安全守卫，含分类（REJECTED_DISABLED / SAFETY / SCOPE / APPROVED）和审计日志写入数据库（`console_ai_audit_log`）。
- **`ContentMaskingUtils`**：PII 脱敏支持 STRICT / PCI / GDPR 三档规则集（卡有效期、IPv4、邮编等）。

### 凭证管理注意事项
- SMTP / SFTP 密码目前以 `String` 形式传递（`M-8`），无法安全擦除。生产环境建议使用密钥文件认证替代密码认证。
- 控制台用户密码使用 Argon2id 哈希存储（V35 迁移）。

## Reporting a Vulnerability

If you find a security issue, report it privately instead of opening a public
issue.

Use GitHub's private vulnerability reporting entry for this repository:

- [Report a vulnerability privately](https://github.com/pinpols/batch-platform/security/advisories/new)

Do not include credentials, production data, tenant data, or active exploit
material in a public issue, discussion, pull request, or CI log. If the GitHub
private reporting entry is temporarily unavailable, contact the repository
owner through a previously verified private channel and only send the minimum
information needed to establish a secure follow-up channel.

Please include:

- A short description of the issue
- Affected module or endpoint
- Reproduction steps
- Expected impact
- Any proposed mitigation

The maintainer will acknowledge a valid private report, coordinate remediation,
and publish a GitHub Security Advisory when disclosure is appropriate. No fixed
response SLA is promised until a staffed security rotation exists.
