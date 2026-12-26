# Console 登录认证开发设计方案

2026-12-26 · Web 控制台、Console API 与 OttoK · 开发分支已实现部分能力，待环境联验

**当前默认路径**是账号密码登录。后端根据账号确定租户与角色，认证成功后把 JWT 写入浏览器的 HttpOnly Cookie。浏览器随后自动携带 Cookie，后端逐次验证身份、租户和权限。默认单账号单会话，新登录会让旧会话失效。前端只保存界面所需的登录标志和用户状态，密码保存与自动填充交给浏览器。

**阅读顺序**　[登录分流](#login) · [业务请求与退出](#session) · [个人中心](#factors) · [接口与数据](#contract) · [交付与验收](#delivery) · [最新工作区复核](#review9) · [生产目标与复核](#target-auth) · [历史依据](#history)

本文是本次认证增强的统一维护入口。基线为 batch-platform `d791174c6`、batch-console `228f3616c` 的 `feature/auth-foundation` 工作区和 batch-toolkit `fee00cb` 的本地变更。图 1 实线及图 2–3 描述当前工作区，功能开关决定可达性。图 4–5 是待决策的目标流程。未连接生产环境，不能据此判断线上已开通哪些能力。

<a id="login"></a>
## 1. 用户如何登录

| 能力 | 仓库默认与启用条件 | 用户看到什么 |
|---|---|---|
| 本地密码 | 默认入口，登录保护按配置触发 | 用户名、密码，必要时增加人机验证 |
| TOTP / 恢复码 | 默认关闭。平台开启且本人已完成绑定时进入密码第二步 | 六位动态码或一次性恢复码，失败后需重新发起登录 |
| Passkey | 默认关闭。平台开启，浏览器支持且存在可用凭证 | 可独立登录，由系统认证器完成本机验证 |
| 企业 OIDC | 按试点 registration 启用，要求映射到本地账号 | 跳转企业身份提供方，回调后使用平台会话 |
| [记住此浏览器](#device-policy) | 前后端已接入，默认关闭，需先经 MFA 验证并选择信任 | 符合策略的设备可减少重复 TOTP，仍需密码 |
| 明确不纳入的登录方式 | 决策排除 | **GitHub OAuth**（企业内网系统不引入个人社交登录）、**短信验证码直接登录**、**邮箱验证码直接登录**（已由 Passkey + TOTP + 企业 OIDC 覆盖，不留预留开关） |

### 图 1　总登录流程与可信设备

图中全部为当前工作区已落地的**实线**路径，记住此浏览器、TOTP、Passkey 与企业 OIDC 均受独立开关控制且默认关闭。关于已决策排除的仅密码新设备阻断验证及 OttoK 设备码授权评估见 [§6.2](#device-policy)。

从上往下读。三个入口并列，每个入口的失败终点均为登录页。用独立终点表示返回，避免跨分支折返。已有 Cookie 的访问先走图 2，身份有效时无需再次登录。

```mermaid
flowchart TB
    L["登录页 · 读取平台能力、企业入口和验证码配置"]
    L --> P["账号密码"]
    P --> C{"按需完成人机验证<br/>账号启用且密码正确？"}
    C -->|通过| M{"平台开启 TOTP<br/>且本人已绑定？"}
    C -->|未通过| F["留在登录页<br/>按提示重试"]
    M -->|是| TDV{"开关开启、策略允许<br/>且浏览器信任有效？"}
    TDV -->|是，免本次重复 TOTP| S
    TDV -->|否，含过期或撤销| H["MFA_REQUIRED<br/>仅发一次性挑战"]
    H --> V{"动态码或恢复码有效？"}
    V -->|错误或过期| R["退回密码表单<br/>重新获取挑战"]
    V -->|通过| OPT{"勾选记住浏览器<br/>且后端允许？"}
    OPT -->|是| NEW["创建可撤销的浏览器信任记录"]
    NEW --> S
    OPT -->|否| S
    M -->|否，当前仅密码| S
    L -->|已开放| K["Passkey"]
    K --> W["浏览器调用系统认证器"]
    W --> A{"凭证存在、断言有效<br/>并满足用户验证？"}
    W -->|用户取消| E["留在登录页<br/>允许重新选择入口"]
    A -->|失败或凭证已移除| E
    A -->|通过| S
    L -->|试点启用| O["企业 OIDC"]
    O --> I{"企业回调有效<br/>且本地身份已映射？"}
    I -->|取消回调、失败或未绑定| J["返回登录页<br/>显示企业登录失败"]
    I -->|通过| S
    subgraph FIN["统一完成认证 · ConsoleSessionCompletionService"]
      S{"本地账号启用<br/>且具备正式角色？"}
      S -->|通过| B["按单会话配置推进版本"]
      B --> T["确定认证方式、等级与时间<br/>签发平台 JWT"]
    end
    S -->|拒绝| X["登录失败，不签发新会话"]
    T --> U["写会话 Cookie<br/>新建信任时另写设备 Cookie"]
    U --> D["建立页面状态或回跳加载 me<br/>受保护请求均走图 2"]
```

**失败与审计的实际位置。** 密码登录按配置检查人机验证、记录失败和退避。Passkey 取消（`NotAllowedError` / `AbortError` / 空凭证）与验证失败由 `webauthn.ts` 分类，Login.vue 与个人中心统一使用 i18n 文案分别轻提示或报错并保留入口，不透出原生英文异常。OIDC 收到失败回调或未找到映射时跳转到 `/login?authError=oidc`，前端显示统一提示。用户直接关闭 IdP 页面时未必有回调。两种入口均须满足本地账号要求，停用账号不能取得新会话。

密码、MFA 和 Passkey 登录由 Controller 的 `@AuditAction` 标记，其中 `auth.login` 返回 `MFA_REQUIRED` 时经 `AuditActionOverridable` 在 `AuditAspect` 改记为 `auth.login.mfa_challenge`（其他未完成挑战态记为 `auth.login.challenge`），不再与已完成签发的 `auth.login` 混计；OIDC 由成功和失败处理器分别记审计，成功处理器先写 Cookie 再调用 `loginAudit.succeeded`。统一完成服务检查传入账号和正式角色，未统一执行签发前审计落库。

**三个容易混淆的地方**

1. 人机验证码用于登录保护。TOTP 用于证明第二个因子。密码正确但返回 `MFA_REQUIRED` 时，后端尚未签发正式 Cookie，也不推进旧会话版本。挑战默认有效 5 分钟，先消费再校验，失败、取消或过期后重新发起。取消能阻止组件提交迟到结果，已经发往服务器的请求仍需核对浏览器会话。
2. Passkey 和 OIDC 有独立入口。图中的本地 TOTP 分支属于密码流程。统一认证强度判断与所有入口强制二步验证是两项不同的能力。企业回调按身份源和稳定主体标识显式绑定，权限取自平台 RBAC。详见[企业 OIDC 试点配置](console-oidc-sso-integration-plan-2026-10-09.md)。
3. Web 与 OttoK 分别建立会话。OttoK 当前本地改动遇到明确的待验证状态会停止请求 `me`。桌面端完整二步交互与旧版本兼容仍待验收。深链不传密码、Cookie 或令牌。

<a id="session"></a>
## 2. 后端如何识别登录用户

### 图 2　当前受保护请求与会话失效

```mermaid
flowchart TB
    A["页面首次加载、刷新、后续读写"] --> B["浏览器自动携带 Cookie"]
    subgraph GUARD["后端 · 每次受保护请求均经过，含首次 me"]
      B --> C{"JWT 有效、未撤销<br/>且会话版本符合策略？"}
      C -->|是| D["建立请求身份"]
      D --> E{"按接口校验租户范围<br/>角色及对象权限"}
      E -->|允许| F["读取本人资料或执行业务"]
    end
    C -->|过期、被替换或缺失| G["401"]
    E -->|拒绝| H["403"]
    H -->|普通拒绝| I["提示权限不足"]
    H -->|明确要求重验| J["标记重验，停止自动重发"]
    G -->|明确要求重验的业务请求| J
    G -->|me 身份失效| K["清登录标志并返回登录页"]
    G -->|登录、换票或认证因子写入| L["停止自动重发，交调用方处理"]
    G -->|其余符合条件的业务请求| M{"换票一次，身份仍有效？"}
    M -->|成功且会话未变化| N["更新 Cookie，原请求最多重试一次<br/>仍须重新通过请求校验"]
    M -->|失败| O["停止重试并提示<br/>由身份查询确认会话失效"]
    P["主动退出"] --> Q["调用 logout，撤销并过期 Cookie<br/>前端按会话代次清理状态"]
```

- **有效期**按 [application.yml](../../batch-console-api/src/main/resources/application.yml) 默认为 2 小时，单会话开启。[local](../../batch-console-api/src/main/resources/application-local.yml) 为 8 小时，单会话关闭。部署可覆盖。Cookie 名为 `batch_console_token`，HttpOnly、SameSite=Lax，Secure 由配置控制，存活期随 JWT。会话版本存储的 TTL 不代表浏览器登录时长。
- **换票**要求请求仍有有效身份，不能靠已过期 JWT 恢复登录。换票会推进单会话版本，保留原始认证时间。当前没有跨重启的长期滑动续期承诺。普通 API 用 Cookie，SSE 的短时票据路径单独处理。
- **跨标签**支持 Web Locks 的浏览器协调 login、MFA verify、Passkey login verify、token、logout 的 Cookie 写入。组件生命周期、请求序号和共享会话版本分别处理离页、迟到响应和跨标签变更。真实多标签、跨副本一致性待验。
- **重验**前端识别明确带有 `STEP_UP_REQUIRED` 或 `AUTH_LEVEL_INSUFFICIENT` 的业务 401/403，阻止自动换票与重发。后端敏感操作重验闭环列入后续设计。普通权限不足仍由后端拒绝。

<a id="factors"></a>
## 3. 个人中心如何绑定和关闭认证因子

### 图 3　绑定与关闭

```mermaid
flowchart TD
    A["个人中心 /system/me"] --> B["读取平台能力与本人绑定状态"]
    B -->|加载中或失败| R["等待或重试，禁止发起 TOTP 绑定"]
    B -->|支持 Passkey| P["输入设备名称，取得注册选项"]
    P --> Q["系统认证器创建凭证，后端验证并保存公钥"]
    Q --> S["刷新凭证列表，可重命名或删除"]
    B -->|已确认未绑定 TOTP| T["生成待确认密钥，用户录入验证器"]
    T --> U{"动态码有效且仍是同一待绑定记录？"}
    U -->|否| V["提示错误或状态冲突，不发恢复码"]
    U -->|是| W["启用并仅本次展示恢复码，提示妥善保存"]
    B -->|已启用 TOTP| M{"选择操作"}
    M -->|重新生成| G["验证当前密码，替换恢复码"]
    M -->|关闭| H["验证当前密码及动态码或恢复码，删除绑定和恢复码"]
    H --> J{"后端要求重新认证？"}
    J -->|是| K["清理状态并退出，返回登录页"]
    J -->|否| L["保留会话，刷新绑定状态"]
    B -->|支持可信设备| TD["查看已信任设备列表与当前设备标记"]
    TD -->|单台取消信任/撤销| TDR["确认后撤销该设备，若为当前设备同步清 Cookie"]
    TD -->|全部撤销| TDA["确认后撤销全部设备并清 Cookie"]
```

**展示与写入规则**

- 卡片分别回答平台支持什么、本人绑定了什么、本次用了什么。共享状态按账号和租户隔离，Passkey 与 TOTP 各有请求序号，全量与局部刷新共用。离页、身份切换、关闭展示时清除临时密钥和恢复码。弹窗返回后重新检查账号与组件是否仍有效。
- Passkey 注册调用 `navigator.credentials.create()`，登录调用 `navigator.credentials.get()`。后端负责挑战、RP ID、Origin 和凭证验证，系统认证器持有私钥并完成用户验证。生产试点使用 HTTPS 和明确的域名及 Origin 清单。当前 TOTP 支持手动录入和本地二维码，长账号兼容性见 [§5.8](#review8)。
- TOTP 发起绑定只允许新增或更新未启用记录。确认绑定还须匹配读取时的待绑定密文，两次写入都要求恰好影响一行。确认成功后才生成恢复码。重新生成和关闭共用绑定记录行锁，[P1-09](#review4-results) 已通过并发回归。登录时区分时间步和一次性恢复码核销。
- 关闭 TOTP 以接口返回的 `disabled`、`sessionsRevoked`、`reauthenticationRequired` 为准。当前单会话开启时推进版本并要求重新登录，关闭时保留会话。前端按返回值决定是否重新读取状态。退出未生效时停止导航，[P2-10](#review4-results) 已修复。

<a id="contract"></a>
## 4. 开发契约与职责

接口前缀为 `/api/console/auth`。字段、类型、必填性与实际路径以 [Console OpenAPI](../api/console-api.openapi.yaml) 为准。普通登录响应只提供状态和资料，令牌由后端写 Cookie。前端 API 客户端统一处理会话与错误。

| 场景 | API | 后端实现 | 前端实现 |
|---|---|---|---|
| 能力发现、密码 | GET capabilities、oidc/provider、public-key，POST login | ConsoleAuthController、ConsoleLoginService | Login.vue、api/auth.ts，按配置使用登录公钥 |
| 密码第二步 | POST mfa/verify | ConsoleAuthChallengeStore、ConsoleTotpService | Login.vue、api/authFactors.ts |
| 通行密钥 | POST passkeys/register 和 passkeys/login 各自的 options、verify，GET passkeys，PATCH/DELETE passkeys/{id} | ConsolePasskeyController、ConsolePasskeyService、WebAuthnVerifier | utils/webauthn.ts、AccountSecurityFactorsManager.vue |
| 身份验证器 | GET totp/status，POST totp/setup、totp/confirm、totp/recovery-codes/regenerate、totp/disable | ConsoleTotpController、ConsoleTotpService、ConsoleTotpMapper | useAccountSecurityState.ts、AccountSecuritySessionCard.vue、AccountSecurityFactorsManager.vue |
| 可信设备 | GET devices，DELETE devices/{id}，DELETE devices | ConsoleTrustedDeviceController、ConsoleTrustedDeviceService、ConsoleTrustedDeviceCookieSupport、ConsoleTrustedDeviceMapper | api/authFactors.ts、useAccountSecurityState.ts、AccountSecuritySessionCard.vue、AccountSecurityFactorsManager.vue、Login.vue |
| 会话与当前身份 | GET me，POST token、logout、change-password | ConsoleSessionCompletionService、ConsoleTokenCookieWriter、ConsoleAuthenticationFilter、ConsoleJwtService、ConsoleSessionRegistry | stores/auth.ts、api/authCookieLock.ts、api/interceptors.ts |

### 4.1 状态与时间语义

| 字段 | 读写约定 |
|---|---|
| authStatus | 新协议只在 AUTHENTICATED 后建立正式会话。MFA_REQUIRED 仅进入挑战。旧响应缺字段有兼容处理，未知的显式状态不能直接视为登录成功。 |
| challengeId | 仅本次流程使用，绑定用途、账号与租户。刷新页面后重新发起，不持久化到浏览器存储。 |
| sessionCreatedAt / authenticatedAt | 平台创建会话时间与实际身份验证时间分开。OIDC 缺 auth_time 时保留未知。 |
| authMethods / authLevel | 当前后端将 Passkey，或主因子加 TOTP/恢复码列为 STRONG。单独密码或 OIDC 为 STANDARD。缺少方法信息为 UNKNOWN。 |
| lastStrongAuthAt / expiresAt | 前者记录满足强认证策略的时间，后者是当前票据过期时间。换票不延长强认证证据的时效。 |
| mustChangePassword | 保留现行改密提示语义。MFA_ENROLLMENT_REQUIRED、PASSWORD_CHANGE_REQUIRED、STEP_UP_REQUIRED 是协议预留或分流状态，不能由枚举推断对应业务流程已全部开放。 |

### 4.2 持久化与运行配置

[迁移 V403](../../db/migration/V403__console_auth_passkey_and_totp.sql) 与 [迁移 V404](../../db/migration/V404__console_auth_trusted_device.sql) 以租户和本地账号关联下列数据。凭证、设备和登录会话分别管理。

| 载体 | 保存内容与约束 |
|---|---|
| console_user_passkey | 每个账号可注册多把凭证，保存唯一凭证 ID、公钥、用户句柄、计数器、标签和使用时间。 |
| console_user_totp | 每账号一条绑定记录，保存加密密钥、启用状态、已使用时间步、绑定及更新时间。 |
| console_user_recovery_code | 仅保存恢复码摘要和使用状态，按账号原子核销，重新生成时替换旧集合。 |
| console_user_trusted_device | 仅保存 256-bit 设备 Cookie 令牌的 SHA-256 摘要、设备名、最近活跃时间、IP、绝对有效期与撤销时间；改密、管理员重置密码或关闭 TOTP 时自动全部撤销。 |
| 短时挑战与会话版本 | Redis 或相应本地实现保存临时状态。多副本须联验跨实例签发与消费，不能将单机通过视作集群验收。 |

环境配置查 [ConsoleSecurityProperties](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/config/ConsoleSecurityProperties.java)。优先核对 `batch.console.security.auth-capabilities` 下的 passkey-enabled、totp-enabled、trusted-device-enabled、passkey-rp-id、passkey-allowed-origins、trusted-device-ttl-days（30）、trusted-device-idle-days（7）、trusted-device-max-per-account（10）、trusted-device-allow-admin（false），再核对 JWT 有效期、Cookie Secure、单会话模式与 OIDC registration。密钥、验证码、完整挑战和恢复码不得进入业务日志、埋点或文档样例。

<a id="delivery"></a>
## 5. 交付顺序和验收

### 5.1 本次工作区进度

| 工作项 | 当前证据 | 仍需验证 |
|---|---|---|
| A1–A4 会话基础 | 时间与强度分离、账号卡片共享数据、未完成认证分流、OttoK 停止继续请求 | 旧票据、静默 SSO、旧客户端、移动入口和浏览器密码保存 |
| F1–F2 登录生命周期 | MFA 互斥、取消释放忙态、失败重取挑战、迟到结果保护、两个 verify 入口加入 Cookie 写锁 | 真实多标签下取消、退出与迟到 Set-Cookie 的最终身份 |
| F3–F4 因子管理 | 离页清敏感内容、弹窗复核、各因子独立刷新序号、未知状态阻止绑定 | 真机跨设备、切租户及会话切换 |
| F5 与 A5 重验 | 认证因子写入遇 401 不重发，明确重验错误可分流 | 后端实际操作范围、证据时效、重验后重新确认目标 |
| P1-04、P2-07、P2-08 | 原三项场景通过，含 PostgreSQL 双事务绑定验证、状态重试及关闭两种分支 | 真实双仓 HTTP 会话撤销与重新登录 |
| [第四轮 P1-09、P2-10](#review4-results) | 已修复并固化回归：后端 `findByAccountForUpdate` 行锁串行化 + 真实 PostgreSQL 双事务并发集成测试通过；前端 `auth.logout()` 返回值检查 + 组件单测通过 | 真实环境多副本与跨标签浏览器端到端联验 |
| [收尾复核（§5.5）](#review5-wrapup) | Passkey 取消/不支持/失败 i18n 分类、登录 `MFA_REQUIRED` 审计改记 `auth.login.mfa_challenge`、前后端静态与测试门禁通过 | 真实 HTTPS 硬件认证器、真实 IdP、OttoK 客户端与多副本验收 |
| 可信设备（Device Verification） | 前后端已落地：V404 迁移、独立 HttpOnly Cookie、角色分级（管理员默认禁止）、Login MFA 勾选框、个人中心设备列表与撤销、改密/管理员重置密码/关闭 TOTP 自动撤销全部设备、8 处配置与 OpenAPI 全量对齐 | 真实环境联验（首次信任、再次登录、清 Cookie、单台/全部撤销、改密/关闭 TOTP 后重登） |
| A6 恢复与设备 | 已有恢复码和多凭证基础 | 备用凭证、最后因子保护、管理员恢复、通知与撤销 |

### 5.2 下一步开发与上线条件

1. **先稳定契约和数据。** 变更先更新 OpenAPI、迁移与后端实现，再在 batch-console 运行 `npm run gen:api` 和 `npm run gen:api:check`。在隔离 PostgreSQL 执行 V403，覆盖发起与确认两种先后顺序、重复确认、恢复码核销、重新生成和关闭。冲突不发新密钥或恢复码，已完成的绑定不被迟到请求覆盖。
2. **再做真实联验。** 用浏览器验证密码管理器、正常密码和挑战失败回退。用 HTTPS 试点域名测试 Passkey 注册、取消、登录、重命名和删除。用真实 IdP 检查映射缺失、取消、回调与认证时间。对照 Web、移动和 OttoK，未完成认证均不能建立正式会话。核对单会话开关、登出、换票、跨标签与 Redis 多副本。
3. **补齐重验与恢复。** 优先选角色提升、因子重置和生产批量重跑。服务端按用户、租户、会话、操作和证据时效裁决。重验成功后重新核对权限与目标，用户确认才再次提交。管理员恢复须审计、通知与撤销，优先保留备用凭证。
4. **灰度和回退。** 先验证试点账号有可用恢复方式，再开放入口。观察分阶段登录成功率、挑战过期率、冲突、换票和注销失败，指标仅记录汇总。异常时停止扩围，保留现有绑定数据和必需认证策略，回退到兼容版本。已绑定 TOTP 的账号不能通过简单关闭全局开关降级为仅密码登录。独立检查数据库与客户端回退兼容性。
5. **后续候选。** 若产品确认必须跨重启保持登录，再设计空闲与绝对期限、可撤销的独立续期凭据和跨标签轮换。后台轮询不计用户活动。GitHub OAuth 需独立身份适配与显式绑定，禁止邮箱自动合并。推送批准与长期可信设备另行评估。原人日估算仅作历史参照。

### 5.3 文档整合时的验证基线

2026-12-26 文档整合时，前端 OpenAPI 漂移检查通过，定向 Vitest 16 文件 111 项通过。后端离线 Maven initialize surefire:test 复用已有编译产物，含 ConsoleTotpServiceTest 在内共 10 类 76 项通过。服务测试使用模拟 Mapper，未执行 PostgreSQL 双事务、真实硬件、真实 IdP、跨标签及生产验收。各轮数字按快照独立统计，不相加。

<a id="review4-results"></a>
### 5.4 第四轮复核（2026-12-26 17:54）

**结论**　上轮 3 个原场景通过。另有两个独立遗漏，建议先处理 P1-09。仅更新本方案，业务代码未改。

| 编号 | 复核结果 | 证据 |
|---|---|---|
| P1-04 绑定并发 | 通过 | [Mapper](../../batch-console-api/src/main/resources/mapper/ConsoleTotpMapper.xml) 的发起和确认均检查未启用，确认还匹配密文。[服务](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/service/ConsoleTotpService.java) 检查影响行数。两个事务先读取同一待绑定记录 A，确认先提交时迟到发起影响 0 行，保留已启用 A。重新发起 B 先提交时旧确认影响 0 行，保留待确认 B。两次确认仅第一次生效。 |
| P2-07 状态未知 | 通过 | batch-console 的 AccountSecurityFactorsManager.vue 63–75、287–290 同时在视图和处理函数限制启用。组件测试覆盖加载中、失败、重试成功后恢复入口。 |
| P2-08 关闭后会话策略 | 原场景通过 | ConsoleTotpServiceTest 覆盖单会话开关，OpenAPI 和生成类型一致。前端正式用例验证要求重登时退出且不再查询；临时用例验证保留会话时仅刷新一次，无退出或导航。退出结果过期另见 P2-10。 |

#### P1-09　并发重新生成或关闭后仍有恢复码残留

ConsoleTotpService.java 118–143、178–185 在读取启用状态后执行删除和逐条插入。当前读取未锁定同一账号的绑定记录。使用 PostgreSQL 两个独立事务执行 Mapper SQL，验证了以下两种交错。

| 操作 | 预期 | 实测 |
|---|---|---|
| 两个窗口同时重新生成，每批 10 条模拟摘要 | 最终只保留最近一批 10 条 | 第二个删除等待第一个事务提交后继续，最终 20 条未使用记录 |
| 重新生成读到已启用，关闭先提交，重新生成随后写入 | 绑定和恢复码均为 0 条 | 绑定 0 条，未使用恢复码 10 条 |

上述数字仅说明持久化状态不一致，未证明关闭后可以使用恢复码登录。建议重新生成和关闭在同一事务内先锁定同一账号的绑定记录，再复核启用状态后处理恢复码，统一加锁顺序。将两组交错固化为 PostgreSQL 集成测试，同时断言旧批次不可用、关闭后不再签发新码。

#### P2-10　退出未生效仍跳转登录页

AccountSecurityFactorsManager.vue 369–374 未读取 stores/auth.ts 182–199 返回的布尔值。退出期间会话已变化时，store 可返回 false。临时组件测试模拟该结果，仍观察到一次 router.replace('/login')。仅证明导航调用，未证明新会话被清除。建议沿用 layout/composables/useHeaderLogic.ts 的处理方式，只有退出实际应用时才跳转。补旧退出与新登录交错的回归用例。

#### 验证边界

- 重跑前端 API 漂移、i18n、定向 Vitest 16 文件 111 项均通过。额外临时组件测试两项，保留会话通过，过期退出导航失败，夹具已清理。
- 后端离线 Surefire 10 类 76 项通过，复用已有编译产物。独立数据库检查使用隔离 PostgreSQL 17.11、最小账号父表、完整 V403 迁移与实际 Mapper SQL，参数替换为模拟值，两个连接按受控顺序提交。临时实例已移除。未通过 Spring HTTP 端到端执行，未做生产、真实多标签、硬件认证器或 IdP 验收。

<a id="review5-wrapup"></a>
### 5.5 当前分支收尾与复核（2026-12-26）

**结论**　第四轮 P1-09、P2-10 及本轮收尾调整全部落地并通过自动化验证，当前 `feature/auth-foundation-stage-a` 分支（图 1–3）具备独立合入基线；图 4、图 5 生产目标保持拆分后续迭代推进，未混入当前分支。

| 收尾项 | 改动与证据 |
|---|---|
| P1-09 恢复码并发串行化 | [ConsoleTotpService](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/service/ConsoleTotpService.java) 的 `regenerateRecoveryCodes` 与 `disable` 均通过 `findByAccountForUpdate` 加同一行锁；新增 [ConsoleTotpConcurrencyIntegrationTest](../../batch-console-api/src/test/java/io/github/pinpols/batch/console/integration/ConsoleTotpConcurrencyIntegrationTest.java) 在真实 Testcontainers PostgreSQL（含 Flyway V403）固化 P1-04 绑定并发、P1-09 双事务重生成与关闭交错三项测试，3/3 通过。 |
| P2-10 退出未生效防误跳 | `batch-console` 的 `AccountSecurityFactorsManager.vue` 已读取 `auth.logout()` 返回值，仅在退出生效时清理并跳转 `/login`；组件回归用例通过。 |
| Passkey 取消与错误 i18n | `batch-console` 的 `webauthn.ts` 增加 `WebAuthnClientError` 及 `isWebAuthnCancelError` / `isWebAuthnUnsupportedError`，`Login.vue` 与 `AccountSecurityFactorsManager.vue` 对取消走 `ElMessage.info`、不支持走 `ElMessage.warning`、其余失败统一走 i18n 错误文案，不透出原生英文 `DOMException.message`；`zh-CN.ts` / `en-US.ts` 对齐并补齐单测与组件测试。 |
| `MFA_REQUIRED` 审计拆分 | 新增 [AuditActionOverridable](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/shared/audit/AuditActionOverridable.java)（位于 `shared.audit`，满足限界上下文隔离），[ConsoleAuthTokenResponse](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/application/contract/response/ConsoleAuthTokenResponse.java) 在 `auth.login` 返回 `MFA_REQUIRED` 时将 [AuditAspect](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/audit/support/AuditAspect.java) 记录动作覆写为 `auth.login.mfa_challenge`，`result` 保持 `SUCCESS` 符合数据库约束；`AuditAspectTenantFallbackTest` 与 `BoundedContextDependencyArchTest` 均通过。 |

#### 收尾验证证据与边界

- **前端（batch-console）**：`gen:api:check`、`check:i18n`（8817 key 对齐、0 缺失）、`typecheck`、`lint:check`（`--max-warnings=0`）、`check:css-tokens`、`check:ui-antipatterns`、`check:readability-calls`、`check:architecture`、`check:maintainability`、`check:docs-freshness`、`build:fast` 全部通过；桌面与移动端（含 `MAccountSessionCard.vue` / `MAccountSecurityCard.vue`）及认证相关 46 个 Vitest 文件 239 项全通过。
- **后端（batch-platform）**：离线 `mvn -o -pl batch-console-api test-compile surefire:test` 执行认证单测、审计切面测试、`BoundedContextDependencyArchTest`、`ConsoleCodingConventionsArchTest` 及真实 PostgreSQL `ConsoleTotpConcurrencyIntegrationTest` 共 9 类 44 项全通过。
- **未覆盖边界**：本轮仍未执行真实 HTTPS 域名下的硬件 Passkey、真实企业 IdP、多标签跨副本浏览器联验及 OttoK 桌面端实机回归，留待环境联验阶段完成。

<a id="review6-full"></a>
### 5.6 前后端全量代码与门禁复核及整改（2026-12-26）

对 `feature/auth-foundation` 分支当前完整 diff（含 `V404` 可信设备链路与移动端安全中心）执行逐文件审查与全套门禁交叉核验；检出的 **6 项系统/安全问题**与 **5 类后端 CI 阻断项**已全部修复并复跑通过：

#### 一、系统与安全问题（全部已修复并回归验证）

| 级别 | 位置 | 问题与修复结果 |
|---|---|---|
| P1 已修 | [ConsoleRateLimitFilter](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/support/ratelimit/ConsoleRateLimitFilter.java)、[ConsoleLoginService](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/support/ConsoleLoginService.java) | **MFA 与 Passkey 登录限流及失败累计**：`/api/console/auth/mfa/verify`、`/passkeys/login/options`、`/passkeys/login/verify` 已纳入 `ConsoleLoginIpRateLimiter`；MFA 动态码/恢复码校验失败已接入 `loginProtectionService.onLoginFailure`，纳入账号退避与人机验证保护。 |
| P1 已修 | [WebAuthnVerifier](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/support/WebAuthnVerifier.java) | **Passkey Origin Fail-Closed**：`allowedOrigins` 为空时不再跳过校验，仅 `rpId=localhost` 允许本地 `http(s)://localhost\|127.0.0.1(:port)`，非本地 `rpId` 未配置白名单直接拒绝；已补 `WebAuthnVerifierTest` 回归断言。 |
| P1 已修 | [ConsoleTotpService](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/service/ConsoleTotpService.java)、[ConsoleTotpController](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/web/ConsoleTotpController.java)、[ConsoleUserAccountService](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/service/ConsoleUserAccountService.java) | **关闭 TOTP 与停用账号同步撤销可信设备**：关闭 TOTP 与管理员停用账号均撤销该账号全部 `console_user_trusted_device`，且 `ConsoleTotpController.disable` 同步清理 `batch_console_trusted_device` Cookie。 |
| P2 已修 | [ConsolePasskeyService](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/service/ConsolePasskeyService.java) | **Passkey 用户名绑定核对**：`beginLogin(username)` 指定了用户名时，`finishLogin` 强制校验断言凭证归属账号忽略大小写一致。 |
| P2 已修 | `batch-console` `Login.vue`、`AccountSecurityFactorsManager.vue`、`MAccountSecurityCard.vue` | **未知挑战态兜底 & 消除双弹窗**：非 `MFA_REQUIRED`（或空 `challengeId`）的 `ConsoleAuthChallengeError` 展示 i18n 错误提示（`login.authChallengeUnsupported`）；未被全局拦截器 `silenced` 的 Axios 错误不再在组件 `catch` 重复弹窗；已补 `Login.mfa.test.ts` 回归用例。 |
| P3 已修 | `batch-console` `Login.vue` | **站内安全跳转**：三处登录成功统一收敛为 `resolveSafeRedirect`，仅放行单斜杠 `/` 开头且非 `//`、非 `/login` 的站内路径。 |

#### 二、后端 CI / 架构规约门禁阻断项（全部已清零）

| 门禁 | 修复内容与复跑状态 |
|---|---|
| `MapperXmlTenantGuardArchTest` | [ConsolePasskeyMapper.xml](../../batch-console-api/src/main/resources/mapper/ConsolePasskeyMapper.xml) `updateUsage` 补齐 `AND tenant_id = #{tenantId} AND account_id = #{accountId}`，实跑通过。 |
| `PositionalArgsConventionTest` | 消除全部 17 处 `return` 三层嵌套调用，实跑通过。 |
| `check-java-readability.py` | [ConsolePasskeyService.java](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/service/ConsolePasskeyService.java) `var row` 改为显式类型 `ConsoleUserAccountRow`，实跑通过。 |
| `check-java-fqn-diff.py` | [ConsoleJwtService.java](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/support/ConsoleJwtService.java) 与 [ConsoleOidcAuthenticationSuccessHandler.java](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/rbac/ConsoleOidcAuthenticationSuccessHandler.java) 8 处行内全限定类名全部改为顶部 `import`。 |
| `check-new-table-doc-coverage.py` | 已在 [database-schema-guide.md](../design/database-schema-guide.md) 登记 `V403` / `V404` 新增的 4 张认证表，实跑通过。 |

#### 三、整改后复核证据

- **前端（batch-console）**：`gen:api:check`、`check:i18n`（8818 key 对齐、0 缺失）、`check:css-tokens`、`check:ui-antipatterns`、`check:readability-calls`、`check:architecture`、`check:maintainability`、`typecheck`、`lint:check`（`--max-warnings=0`）全绿；桌面/移动端与认证相关 Vitest **46 文件 240 项全通过**。
- **后端（batch-platform）**：9 项 Python CI 门禁脚本（含 `check-java-readability.py`、`check-new-table-doc-coverage.py`、`check-console-openapi-paths.py`、`check-env-variable-governance.py`、`check-feature-switch-registry.py`、`check-helm-env-sync.py`、`check-docs-structure.py`、`check-doc-timestamp-policy.py`、`check-code-doc-references.py`）全绿；Maven 离线编译与测试（全部 `*ArchTest`、`*ConventionTest`、认证/限流/审计/可信设备单测及真实 PostgreSQL `ConsoleTotpConcurrencyIntegrationTest`）**96 项全通过**。

<a id="review7"></a>
### 5.7 未提交工作区联合复核（2026-12-26 22:39）

**结论**　当前 `feature/auth-foundation` 初查含前端 51 个、后端 84 个已修改或未跟踪文件，两仓均无暂存项。§5.5、§5.6 记录较早快照，本轮新增改动需单独判断。P1-09 和 P2-10 通过。建议先修正 OIDC 批量导入及移动文件列表，恢复前端测试全绿后再合并。以下仅记录评审，不改业务实现。

#### 业务和契约

| 编号 | 证据与影响 | 整改及回归 |
|---|---|---|
| P1-11 OIDC 批量导入改变标识 | OidcIdentityBindingsDrawer.vue 308–337 将逗号、空格、分号和制表符统一切分，只取前两段。临时组件测试输入 `alice,"team,42"`，传给批量 API 的 subject 变为 `team`。后端 ConsoleOidcIdentityService 125–168 按收到的值处理，无法还原原始字段。未向真实 IdP 写入。 | 使用支持引号的 CSV 解析，明确分隔符。列数不符、引号未闭合和空字段应给出行号并阻止错误行提交。预览最终映射，保持 subject 原值。 |
| P1-12 OIDC 批量操作切换范围后仍显示旧数据 | 同一抽屉 344–391、552–564。组件测试切换 tenantId 后原批量文本仍在，旧请求完成后仍提示成功。文件读取和提交结果未校验 contextSequence。后端有管理员和配置租户校验，本次未证明跨租户写入。 | 切换范围、关闭抽屉时隔离草稿和结果。文件读取、提交、反馈和列表刷新均核对原作用域，写入结果未知时按原租户回查。 |
| P2-13 手机文件列表与筛选标签不一致 | MFileList.vue 362–386、476–483。375px Chrome 点击今日到达，再通过细分状态选择全部。标签变成全部，最后一次 pageSize=15 的请求仍为 arrivalToday=true。状态值原本就是空字符串，watch 未触发。 | 同时监听日期与状态或统一由一个入口刷新。测试从今日切回全部、清空状态各只请求一次，并核对列表数据。 |
| P2-14 登录页信任选项与账号策略 | Login.vue 133、398–401、461 和 ConsoleTrustedDeviceService 67–88、125–130。勾选框只看全局能力，管理员默认不可签发信任记录。浏览器输入第六位立即提交，之后再选信任已来不及。 | 挑战返回本账号是否可选。将选项放到验证码之前或明确说明自动提交时机。不能签发时避免承诺下次免验证。 |
| P2-15 长账号绑定二维码空白 | 批量开户允许 128 位 ASCII 用户名。按 TotpCodec 的 URI 格式用 100 位测试账号生成 216 字节，qrSvg.ts 29、87 上限 213 字节，TotpQrCode.vue 捕获后不渲染图案。手动密钥仍可用。 | 扩展容量或使用成熟编码器，失败显示明确的手动录入提示。覆盖 128 位账号、转义字符与解码往返。 |

#### UI、移动交互与规范

- **P2-16 改密抽屉焦点。** 在 320×640、375×812 模拟视口打开 MMyAccount.vue 57–91 的改密抽屉，焦点仍在背景按钮，Tab 继续访问背景，Escape 未关闭。复用 useMobileDialogFocus，验证首焦点、焦点循环、取消及焦点归还。
- **P2-17 手机安全页签。** MAccountSecurityCard.vue 3–9、640–656 用 v-show 切换。浏览器显示模拟绑定密钥后切到会话状态，再切回仍能看到旧值。建议离开安全页签时清理敏感展示并阻止迟到回填，恢复码未保存时先提示。仅证实当前组件内保留。
- **移动告警产品范围（已确认）。** 批量确认及两项专属回归随功能下线，最终决定见 [§5.8](#review8) P2-18。
- **重复请求。** 模拟首访 /system/me 记录 3 次 capabilities，/m/account 记录 2 次。合并同作用域在途读取，保留切账号和重新激活时的失效处理。

#### 核验范围与限制

- 追加复核时前端增至 54 个文件。补查 JobInstanceDiagnosisPanel.vue、jobInstanceDiagnosisPanel.css 和 MJobInstanceDetail.vue，定向 3 文件 37 项通过，包含与首轮重叠的测试，未做真机作业诊断验收。CSS Token 和 i18n 复跑通过。
- 前端定向 Vitest 51 文件 289 项中 288 通过。MFileList.filter.test.ts:118 仍按服务端原顺序断言，页面已将常用状态置顶。临时只调整顺序预期后该文件 4 项通过，原测试未改。此项与 P2-13 独立。OIDC 三个临时反例已清理。
- API 漂移、i18n 8853 项、类型、CSS Token、UI 反模式、架构、可读性、规模及改动源码 ESLint 通过。后端离线 Surefire 98 项通过，含 Testcontainers PostgreSQL 17.11 并发 3 项。复用已编译产物，核对变更 Java 时间戳，无全量重编译。
- Chrome 本地 Vite 加模拟 API，覆盖登录、桌面个人中心、手机账户、文件、告警，宽度 320、375、850、1440 按页面抽查。正常夹具下未见整页横向溢出。MFA 首焦点与单次提交通过。Core Image 可识别 121、136、171、210 字节的合成二维码样本。未验真实 IdP、硬件 Passkey、手机软键盘、读屏、生产环境或全业务端到端。

#### 整改落地与复核闭环（2026-12-26 22:57）

以下保留 22:57 的整改记录。当前验收以 [§5.8](#review8) 为准，OIDC 标识保真和文件规模门禁仍需处理。

| 编号 / 项 | 修复要点 | 回归验证 |
|---|---|---|
| P1-11 OIDC 批量 CSV 解析 | 抽取 `oidcBatchCsv.ts`（RFC 4180 双引号与 `""` 转义、支持逗号/制表符、严格校验恰好两列），无效行标注行号并阻断提交，提交前展示映射预览 | `OidcIdentityBindingsDrawer.test.ts`（含 `alice,"team,42"` 与错误行拦截）通过 |
| P1-12 OIDC 批量上下文隔离 | 切租户、切 `system` 作用域或关闭抽屉时清空草稿与结果并递增上下文/写入版本号；异步文件读取、批量提交响应、错误回查与 `saving` 释放均校验原作用域 | `OidcIdentityBindingsDrawer.test.ts` 切换租户与迟到响应/文件读取用例通过 |
| P2-13 手机文件筛选一致性 | `MFileList.vue` 统一由 `watch([statusFilter, arrivalToday])` 驱动重置刷新，移除易漏触发的 `suppressStatusResetFor` 与重复 `reset`；同步置顶常用状态排序测试 | `MFileList.filter.test.ts` 5/5 通过（含今日到达切回「全部」单次请求断言） |
| P2-14 可信设备资格与 MFA 交互 | 后端 `ConsoleAuthTokenResponse` 与 OpenAPI 新增 `trustedDeviceEligible`（由 `ConsoleTrustedDeviceService.isAccountEligible` 计算），重新生成 `api.generated.ts`；`Login.vue` 按账号资格展示勾选框并移至 6 位验证码输入框上方 | `ConsoleLoginServiceTest`（4/4）与 `Login.mfa.test.ts`（7/7）通过 |
| P2-15 长账号二维码容量 | `qrSvg.ts` 扩展至 ISO/IEC 18004 Versions 1–20（ECC M 上限 666 字节）；`TotpQrCode.vue` 编码失败展示明确手动录入提示 | `qrSvg.test.ts`（3/3）及 macOS Core Image 解码往返 216 / 244 / 264 / 596 字节全部精确匹配 |
| P2-16 手机改密抽屉焦点 | `MMyAccount.vue` 接入 `useMobileDialogFocus`，面板 `tabindex="-1"`，支持首焦点接管、Tab 循环、Escape 关闭及焦点归还 | `MMyAccount.test.ts`（2/2）通过 |
| P2-17 手机安全页签敏感清理 | `MAccountSecurityCard.vue` 监听 `section` 离开安全页签时立即清空 TOTP 密钥/恢复码并阻断迟到回填；未复制恢复码时切换页签经 `confirmActionSheet` 提醒 | `MAccountSecurityCard.test.ts`（4/4）与 `MMyAccount.test.ts` 通过 |
| 移动告警批量确认恢复 | 恢复 `MAlerts.vue` 批量确认栏、`batchAckOpen` 及单批互斥保护（保留新版 AI 排障按钮布局），恢复 `MAlerts.context.test.ts` 两项回归用例 | `MAlerts.context.test.ts` 6/6 通过 |
| 个人中心重复请求合并 | `useAccountSecurityState.ts` 对同一 `scopeKey` 的在途 `refreshAll` 复用同一 Promise，保留切账号与重新激活刷新 | `AccountSecuritySessionCard.test.ts` 4/4 通过 |

- **前端复核**：`gen:api:check`、`check:i18n`（8860 key 对齐、0 缺失）、`check:css-tokens`、`check:ui-antipatterns`、`check:readability-calls`、`check:architecture`、`check:maintainability`、`typecheck`、`lint:check`（`--max-warnings=0`）与 `check:docs-freshness` 全绿；12 个核心回归测试套件 53/53 通过。
- **后端复核**：Maven 离线编译与认证/规约单测 53/53 全通过，后端 Python 治理门禁全绿。未变范围：真实手机、硬件 Passkey、真实企业 IdP 及生产环境联验仍待上线前按既有清单完成。

<a id="review8"></a>
### 5.8 双仓增量复核（2026-12-26 23:43 北京时间触发）

**暂缓合并。** 原 7 项中 6 项通过定向回归，P1-11 部分修复。个人中心首访重复请求已消除，手机告警按产品决定仅支持逐条确认，诊断面板超出规模预算。本轮只更新评审记录。

#### 原问题回归

| 编号 | 结论 | 本轮证据与剩余边界 |
|---|---|---|
| P1-11 | 部分修复 | 逗号、转义、错误行阻断及预览已有覆盖。直接运行 oidcBatchCsv.ts，输入 `alice," team,42 "` 得到带首尾空格的 ` team,42 `。OidcIdentityBindingsDrawer.vue 391–399 和 api/oidc.ts 原样发出。ConsoleOidcIdentityService.java 128 批量执行 trim，162 写入 `team,42`，单条接口 69 保留原值。若 IdP 区分两者，预览和绑定对象可能不同。统一按原值比较和写入，若产品禁用边界空格则显式拒绝该行。补单条、批量、回读一致性测试。未向真实 IdP 写入。 |
| P1-12 | 通过 | 抽屉组件测试覆盖换租户清空草稿、迟到提交与文件读取失效。关闭及切 system 的版本失效逻辑见 426–438、598–611，批量写入按原租户回查。未模拟真实跨租户并发。 |
| P2-13 | 通过 | 375px Chrome 从今日到达经细分状态切到全部。列表 pageSize=15 依次无日期、带 arrivalToday=true、无日期，每次切换各一次。pageSize=1 为独立计数。筛选和租户用例通过。 |
| P2-14 | 通过 | ConsoleLoginService.java 142–150 按账号策略返回 trustedDeviceEligible，DTO、OpenAPI、生成类型及登录页一致。单测覆盖资格分流。375px 勾选框在验证码前，验证码获焦，填满六位只发一次且 trustDevice=true。 |
| P2-15 | 通过 | Core Image 对合成 URI 121、216、244、500 字节逐字往返一致，包含 100、128 位账号。TotpQrCode.vue 有手动录入提示。未验证实体摄像头。 |
| P2-16 | 通过 | 320×640、375×812 打开改密抽屉焦点在面板，Tab 到取消，Escape 关闭。组件用例覆盖焦点归还。 |
| P2-17 | 通过 | 375px 显示模拟绑定密钥后转会话页再返回，旧密钥不再显示。组件测试与源码核对敏感状态清理、迟到回填隔离和未保存恢复码提醒。 |

#### 本小时新增改动与独立复核

两仓均为 feature/auth-foundation，HEAD 仍为前端 `228f3616c`、后端 `d791174c6`，当前分支窗口内无新提交，暂存均为零。按本地修改时间筛选 22:43–23:43（含该分钟），前端 44、后端 5 个文件。时间戳无法重建逐行历史，按全部未提交差异复查，前端 48 个修改、23 个未跟踪，后端 36 个修改、48 个未跟踪，含文档和测试。下列结论针对复核时工作区。

- **P2-18 已关闭（2026-12-26 23:58 产品确认）。** 手机告警仅保留逐条确认。无需恢复批量入口、批量确认期间切换租户和单批互斥两项专属测试，不计入缺陷或合并阻塞项。375px 模拟租户管理员加载两条 OPEN 告警，均显示单条确认入口。单笔去重、失败解锁和轮询中刷新用例通过。
- **P2-19 诊断面板超限。** JobInstanceDiagnosisPanel.vue 从 1103 增至门禁报告的 1303 行，超过 1200 行。建议提取手机诊断事实列表及折叠展示，保留桌面排序、恢复建议和风险提示，复跑规模门禁。
- **P2-20 同一租户内 CSV 读取可能覆盖新草稿。** 抽屉 148、200、372–382 仅校验租户和抽屉上下文。先选 A 再选 B，若 A 最后完成可覆盖 B，读取中手改文本也会被覆盖。读取失败无本地错误分支。建议文件选择与手改共用草稿版本，读取中禁止提交旧预览，失败保留草稿并提示。静态发现，未实测乱序。
- **请求与交互。** 桌面 1440×900、850×720 和手机 320、375 宽度个人中心各首访一次，capabilities、passkeys、TOTP 状态、设备、OIDC 和登录历史分别只请求一次。检查同作用域在途复用和切账号失效。手机作业详情与账户页的自定义 tablist 未见方向键处理及页签与面板的显式关联，建议补左右键、焦点移动及关联属性，追加键盘回归。
- **其余范围。** 后端小时内为登录服务、响应、单测、OpenAPI 和本方案。连同存量差异核对 Cookie 会话、OIDC、Passkey、TOTP、可信设备、登录历史、持久化迁移、配置与开关。前端覆盖登录路由、拦截器、用户角色、账户、偏好和系统状态，另查移动布局、改密提示、文件和告警筛选、作业列表与详情、JSON 展示、AI 排障、诊断与恢复、工作流进度和查看器、双语词条及移动页面规则。作业、工作流及运维写入未做真实业务联验。

#### 本轮验证

- 前端 Vitest 153 文件 785/785，UI 规则脚本 9/9。API 类型漂移、类型检查、双语、CSS Token、UI 反模式、架构、调用可读性、改动源码 ESLint、前端文档新鲜度通过。规模门禁失败见 P2-19。
- 后端离线 Surefire 99/99，无跳过，含 Testcontainers PostgreSQL 并发 3 项。复用编译产物，61 个变更 Java 文件对应 class 均存在且时间不早于源码。未全量重编译。
- 浏览器为本地 Vite、Chrome 与模拟接口，覆盖登录、桌面个人中心、手机账户、文件及告警。未验证真实手机、软键盘、读屏、企业 IdP、实体 Passkey、生产部署及全量 CI。

<a id="review9"></a>
### 5.9 本地待合并代码联合审查（2026-12-27 北京时间）

**合并建议**　认证分支先处理 P1-11、P2-19 和 P2-20。通知渠道分支独立处理 P1-21，避免将应用层放行但数据库拒绝的渠道作为已支持功能交付。P2-18 按产品决定关闭，手机告警只需逐条确认。

#### 本地范围与基线

| 位置 | 本轮边界 | 核对内容 |
|---|---|---|
| batch-console，feature/auth-foundation | HEAD 与本地 main 同为 `228f3616c`。58 修改、23 未跟踪，无暂存 | 延续 [§5.8](#review8) 的 71 个文件，追加 10 个文件。覆盖登录与账户、OIDC、API 客户端与生成类型、角色与系统状态、桌面及手机业务、诊断、工作流、布局、词条与检查脚本。增量为文档入口、VitePress 主题、右键菜单、划词浮层和测试。 |
| batch-platform，feature/auth-foundation | HEAD 与本地 main 同为 `d791174c6`。36 修改、48 未跟踪，无暂存 | 84 个文件含本方案。与 §5.8 相比业务源码时间戳未变。核对认证、会话、审计、OIDC、因子、设备、映射及迁移、OpenAPI、环境与部署配置，复用上轮后端认证验证。 |
| batch-platform-notification-spi，fix/notification-channel-spi | 从 `d791174c6` 增加 `d3d14b3e6`，13 个文件，工作区干净 | 新增、更新、试发、订阅分发、重试和投递结果，WEBHOOK、EMAIL、SMS、发送器注册与配置校验，联查数据库、DTO、契约和测试。 |
| 前端 feature/ottok-desktop-integration | 分支头 `91eaa993d` 与 main 历史提交 `a6256c5be` 文件树相同，合计补丁 stable patch-id 一致 | 已包含在 #574，主干随后有 #576 修正。无需再次合并旧分支。 |

按本地分支和工作树清单计 178 个文件变更项，含测试、配置和文档。沿用上一轮未变部分的证据，重点复核新增差异和跨模块行为。未拉取远端、合并分支或改动产品代码。

#### 新发现与验收条件

1. **P1-21 通知渠道注册范围超出持久化及 API 契约。** 通知分支 DefaultConsoleNotificationApplicationService.java 188–202、219–233、285 起允许已注册类型。NotificationSenderRegistry.java 39–55 查找前去空格并转大写，写入仍用原值。SlackNotificationSender.java 57–58 已注册 SLACK。DefaultConsoleNotificationApplicationServiceTest.java 568–586 以模拟 mapper 断言 FEISHU 创建成功。实际 V49 第 20 行只允许 EMAIL、DINGTALK、WECOM、WEBHOOK、SMS，未找到解除该约束的后续迁移。OpenAPI 16168、16183 也仅列这五种。隔离 PostgreSQL 17.11 执行原 V49 建表段，WEBHOOK 写入成功，FEISHU、SLACK 和小写 sms 均被 ck_notification_channel_type 拒绝。已验证数据库行为，未推断真实 HTTP 状态码。建议先统一产品允许范围和大小写规则。若维持五种，在服务层明确拒绝扩展类型。若开放扩展，同步迁移、OpenAPI、生成类型和选择器。回归须经过真实 mapper 创建、更新、回读及试发，覆盖未注册类型。
2. **P2-22 系统主题在独立文档页失去跟随能力。** LayoutHeader.vue 634、DocsUnavailable.vue 44 传入 app.theme，docsRegistry.ts 59–79 把系统偏好解析为当时明暗值。文档主题 index.ts 63–75 以 URL 参数优先，系统变化时只更新 auto 或 system。用实际函数模拟系统从浅色改为深色，带 `?theme=light` 时仍为浅色，移除参数后变为深色。建议保留跟随模式，显式指定浅色或深色的链接仍保持固定。补独立标签页、控制台偏好切换及刷新测试。此处为函数级复现，未验完整文档站构建。
3. **P2-23 改密框显示密码后右键行为改变。** useSmartContextMenu.ts 38 只判断当前输入类型，MyAccount.vue 129–132 支持明文切换。1440×900 本地 Chrome、中文模拟租户管理员，在当前密码框用合成右键事件验证，隐藏时保留原生菜单，显示后事件被拦截且出现自定义菜单。建议用稳定的 data-native-contextmenu 容器标记覆盖两种显示状态，复测当前密码、新密码和确认密码。仅确认菜单行为，未发现凭据外发证据。

#### 遗留与本轮验证

- P1-11 的批量 subject 仍在 ConsoleOidcIdentityService.java 128 被 trim。P2-20 的文件读取仍未隔离同范围内的新草稿。P2-19 的 JobInstanceDiagnosisPanel.vue 仍为 1303 行，超过 1200 行门禁。P1-12 与 P2-13 至 P2-17 的上轮结论保留。手机页签键盘建议仍见 §5.8。
- 前端新跑 Vitest 105 文件 590/590，含文档注册、右键、OttoK、文件中心、移动视图、系统、登录、诊断和认证 API。71 个变更 src 源码文件 ESLint、类型、API 漂移、双语、CSS、UI、架构、调用可读性、文档链接及新鲜度通过。规模门禁失败。API 漂移检查仅对配对认证工作区，无法发现通知分支与数据库的语义差异。
- 通知分支首次复用编译产物运行 294 项，8 个失败、1 个错误，涉及终态恢复及订阅。发现 6 个 class 缺失或早于源码，重新编译后 7 个定向类 87/87，通过前述两组集成测试 16/16，原范围复跑 294/294 无跳过。各轮有重叠，不能相加。初次失败根因未确定。认证工作区沿用 §5.8 的 99/99，未计入本轮新跑数量。
- 三处差异空白检查通过。未验证远端 CI、完整合并态构建、真实通知供应商、外部 IdP、硬件 Passkey 或实体手机。以上发现仅记录评审与验收要求。

#### §5.8 / §5.9 全量整改与复核闭环（2026-12-27 00:58）

| 编号 / 项 | 修复要点 | 回归验证 |
|---|---|---|
| P1-11 OIDC 批量 `subject` 保真 | `ConsoleOidcIdentityService.bindBatchItem` 移除 `subject.trim()` 与单条 `bind()` 统一按原值比较与写入；前端 `OidcIdentityBindingsDrawer.vue` 单条绑定同步保留 `subject` 原值 | `ConsoleOidcIdentityServiceTest`（含 `" team,42 "` 批量写入、判重 `SKIPPED` 与单条一致）与 `OidcIdentityBindingsDrawer.test.ts` 通过 |
| P1-21 通知渠道 SPI 范围与大小写 | `DefaultConsoleNotificationApplicationService`（`fix/notification-channel-spi` 分支）新增 `normalizeAndRequireChannelType`，统一去空白并转大写后严格限定五种契约/DB 渠道（`EMAIL`/`DINGTALK`/`WECOM`/`WEBHOOK`/`SMS`），服务层显式拒绝 `SLACK`/`FEISHU` 等超出持久化约束的扩展类型 | `DefaultConsoleNotificationApplicationServiceTest`（32/32）与 `ConsoleNotificationChannelCreateIntegrityIntegrationTest`（真实 HTTP + PostgreSQL Testcontainers 创建/更新/回读/试发及 `SLACK`/`FEISHU` 400 拒绝）通过 |
| P2-19 诊断面板规模超限 | 抽取 `src/components/diagnosis/DiagnosisFactsSection.vue` 承载移动端事实分组折叠与桌面事实网格，保留全部排序、恢复建议与提示逻辑；`JobInstanceDiagnosisPanel.vue` 降至 1106/1200 行 | `JobInstanceDiagnosisPanel.test.ts`（19/19）与 `check:maintainability` 通过 |
| P2-20 OIDC 同租户 CSV 读取与草稿竞态 | `OidcIdentityBindingsDrawer.vue` 引入 `draftSequence` 与 `readingCsv`，文件选择与手动输入共用草稿版本、读取中禁用提交、乱序迟到忽略、读取失败保留草稿并提示（同步双语词条） | `OidcIdentityBindingsDrawer.test.ts`（5/5，覆盖文件 A/B 乱序、读取中手改、禁用提交与失败保留草稿）通过 |
| §5.8 移动端自定义 `tablist` 键盘与 ARIA | `MJobInstanceDetail.vue`、`MMyAccount.vue` 与 `MAccountSecurityCard.vue` 补齐 `ArrowLeft`/`ArrowRight`/`Home`/`End` 切换、焦点移动、roving `tabindex` 及 `aria-controls`/`role="tabpanel"`/`aria-labelledby` 关联 | `MJobInstanceDetail.test.ts`（17/17）与 `MMyAccount.test.ts`（3/3）通过 |
| P2-22 独立文档页系统主题跟随 | `docsRegistry.ts` 新增 `serializeDocsThemeParam`，`auto`/`system` 保留 `?theme=system`、`light`/`dark` 固定明暗；VitePress 主题 `onMediaChange` 仅在非显式固定链接时响应系统变化 | `docsRegistry.test.ts`（7/7）通过 |
| P2-23 密码明文切换后原生右键菜单 | `StrongPasswordInput.vue`、`MyAccount.vue`（当前密码/确认密码）与 `Login.vue` 密码字段容器统一标注 `data-native-contextmenu`，隐藏与明文两种状态均放行原生菜单 | `useSmartContextMenu.test.ts`（5/5，覆盖当前/新/确认密码两种状态）通过 |
| 持久化键回归同步 | `src/constants/storageKeys.test.ts` 同步登记新增的 `lastLoginMethod` 键 | 全量 Vitest 575 文件 / 3187 项通过 |

- **本地交付前门禁**：前端 `gen:api:check`、`check:i18n`（8903 key 对齐）、`check:css-tokens`、`check:ui-antipatterns`、`check:readability-calls`、`check:architecture`、`check:maintainability`、`check:docs-freshness`、`typecheck`、`lint:check`（`--max-warnings=0`）、全量 Vitest（575/575）与 `npm run build` 均已通过；后端认证/OIDC 单测（28/28）与通知 SPI 单元及 PostgreSQL 集成测试通过。未变边界：真实企业 IdP、硬件 Passkey、实体手机与生产部署联验仍待线上前按清单完成。

<a id="target-auth"></a>
## 6. 生产目标与流程复核（2026-12-26）

**以下为候选设计，未启用。** 当前已实现三路认证、按账号触发的密码第二步、单会话版本及部分审计。新增策略需先确认适用角色、恢复责任人、旧客户端兼容和灰度范围。图 4、图 5 不改变图 1–3 的实际行为。

### 图 4　目标登录策略与有限重试

```mermaid
flowchart TB
    A["选择登录方式"] --> B{"入口限流、风险与锁定策略允许？"}
    B -->|否| X["拒绝并记录结果，返回登录页"]
    B -->|是| C["验证密码、Passkey 或企业身份<br/>失败按图 1 回流"]
    C -->|成功| D{"本地账号、租户和角色仍有效？"}
    D -->|否| X
    D -->|是| DEV{"仅密码、未启用 MFA<br/>且策略要求验证陌生浏览器？"}
    DEV -->|是| CHECK{"独立渠道确认？"}
    CHECK -->|失败或超时| X
    CHECK -->|通过| E
    DEV -->|否| E{"本次认证证据满足策略？<br/>仅按策略认可浏览器信任"}
    E -->|否，已有可用因子| M["进入补充验证，按策略选择因子"]
    M -->|动态码或恢复码| V{"挑战仍有效且验证成功？"}
    V -->|错误但仍有次数| R["原子计次，留在验证页"]
    R --> V
    V -->|超限或过期| X
    V -->|成功并唯一消费| SAVE["本人选择且策略允许时记住浏览器"]
    SAVE --> G
    M -->|其他认可因子通过| G
    E -->|否，缺少必需因子| Y["受限绑定引导<br/>先完成可信身份确认"]
    Y -->|完成后重新裁决| D
    E -->|是| G{"本地密码是否必须更新？"}
    G -->|是| H["受限改密，完成后重新认证"]
    H --> A
    G -->|否| T["最终复核账号与策略<br/>记录裁决，按策略推进版本"]
    T --> U["写入认证证据并签票<br/>记录实际签发结果"]
```

- **重试预算。** 候选为每个 MFA 登录挑战最多 3 次提交，包含首次，可评估至 5 次。总有效期 5 分钟，从签发起算，重试不延期。仅明确的输入错误允许原挑战重试。跨挑战累计失败并限流，成功只能消费一次。过期、超限、取消、网络结果未知分开处理，不自动重放。当前 `ConsoleAuthChallengeStore.consume` 先删除再验证，改造需同步后端原子状态、错误码、OpenAPI、Web 与 OttoK。此预算不适用于 WebAuthn 挑战，也不允许复用已成功的动态码。
- **策略顺序。** 入口风控和账号状态检查先行，已有必需因子须先验证。若必须绑定但无可用因子，只发范围受限的引导凭据，按预先批准的身份确认或管理员恢复流程办理。禁止仅凭密码替换既有因子。强制改密只适用于受本平台管理的密码，当前 `mustChangePassword` 仍为非阻断提示。两个受限流程都不得签发正式业务 Cookie 或提前挤掉现有会话。
- **统一裁决。** Passkey 登录当前由前端请求 `userVerification: required`，后端检查 UV。是否还需要额外因子由业务策略决定。OIDC 缺可信认证证据时不能凭回调时间提升等级。登录失败对外提供可操作提示，具体内部拒绝原因留审计。

### 图 5　目标敏感操作重验

```mermaid
flowchart TB
    A["关闭 TOTP、重置因子、角色提升<br/>生产批量终止或重跑"] --> B{"会话与业务权限仍有效？"}
    B -->|身份失效| C["返回登录页"]
    B -->|权限不足| D["拒绝操作"]
    B -->|通过| E{"认证强度与时效满足本次操作？"}
    E -->|是| F["执行授权操作并审计结果"]
    E -->|否| G["返回明确重验状态<br/>暂停写操作"]
    G --> H{"指定因子重验成功？"}
    H -->|取消、失败或过期| I["保留未提交状态，原操作未执行"]
    H -->|通过| J["绑定账号、租户、会话与操作范围<br/>记录短时重验证据"]
    J --> K["重新展示目标与影响，用户确认后提交"]
    K --> B
```

当前关闭 TOTP 已校验当前密码及动态码或恢复码。图 5 描述跨业务统一的重验机制。普通换票不更新强认证时间，重验不能替代 RBAC 或审批。重复提交、取消、权限变化、目标变化和结果未知都要有独立验收用例。

### 6.1 五项评审意见的处理结论

| 意见 | 复核结论与验收点 |
|---|---|
| 有限重试 | 属于策略调整。现状一次消费。目标要求两个并发正确请求最多完成一次，最后一次失败与过期均不能继续。 |
| 强制策略 | 账号停用检查和部分登录保护已有实现。统一锁定、阻断式改密和强制 MFA 绑定需单独落地。验证受限阶段不能访问业务接口。 |
| 失败回流 | 原图已有部分失败边，图 1 已拆分系统认证器取消、凭证不可用、企业回调失败和未映射。真实认证器与 IdP 待验。 |
| 统一完成与后续重验 | 已有本地账号、角色检查及认证证据。审计按实际入口标注。图 2 区分身份失效、普通拒绝与要求重验，图 5 单列目标。 |
| 权限与排布 | 密码分支自上而下。图 2 用边框表示每次受保护 API 的校验范围，公开入口与受保护接口分别处理。 |

**规范依据。** [NIST SP 800-63B-4](https://pages.nist.gov/800-63-4/sp800-63b.html) 对认证保障等级、限流及抗钓鱼能力分别提出要求，未规定本项目的 3–5 次挑战预算。[WebAuthn 用户验证](https://www.w3.org/TR/webauthn-3/#sctn-verifying-assertion) 要求在依赖方要求用户验证时核验 UV。平台内部 STRONG 标签不能单独证明符合某个 NIST 保障等级。

<a id="device-policy"></a>
### 6.2 设备验证与可信浏览器的决策结论（2026-12-26）

**已拍板决策：**
1. **落地「记住此浏览器（可信设备）」**：服务于已绑定 TOTP 的账号，在满足角色策略、30 天绝对有效期与 7 天空闲超时内减少重复动态码输入；管理员默认禁止豁免；改密、管理员重置密码、关闭 TOTP 时自动撤销全部可信设备。
2. **明确不做「仅密码 + 独立渠道（邮件/短信）新设备阻断验证」**：企业生产调度控制台已明确排除短信验证码、邮箱验证码直接登录与 GitHub 个人社交 OAuth，不再为纯密码账号引入外部通道阻断流程；低风险普通账号仅保留登录审计与后续只读提醒，高风险/管理员账号统一通过绑定 Passkey / TOTP 或企业 OIDC SSO 提升认证等级。

| 场景 | 何时触发 | 本项目决策 |
|---|---|---|
| GitHub 式新设备邮件/独立渠道阻断验证 | 未开启 2FA 的密码账号遇到陌生浏览器时发邮件或移动端确认 | **明确不纳入**（图 1 已移除对应虚线分支）；高安全需求统一走 Passkey / TOTP / 企业 OIDC，不依赖邮件或短信通道。 |
| 记住此浏览器（可信设备） | 已完成 MFA 的用户自愿选择在个人浏览器减少重复验证 | **已落地**：V404、ConsoleTrustedDeviceService、独立 HttpOnly Cookie、`/api/console/auth/devices` 管理接口、Login.vue 勾选框及个人中心设备管理均已接入，默认关闭，8 处配置与 OpenAPI 对齐；改密/重置密码/关闭 TOTP 自动全部撤销。真实环境仍待验收。 |
| [GitHub Device Flow](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/authorizing-oauth-apps#device-flow) | CLI 等客户端展示短码，用户在已登录的浏览器确认授权 | OttoK 后续如需免输入平台密码，可独立评估。Web 端日常登录无需输设备码。 |

浏览器标识只能表示曾经认可的浏览器环境。清除 Cookie、换浏览器或撤销后按陌生环境处理。IP 和 User-Agent 只辅助提示。识别记录不能单独签发会话、刷新强认证时间或替代敏感操作重验。已通过满足策略的 Passkey 或本次 MFA 时，避免重复邮件验证。企业 OIDC 按可信 IdP 证据另行判断。

**上线前验收**　普通账号默认不勾选，管理员和共享终端不免重复 MFA。验证首次登录、再次登录、清除 Cookie、撤销单个或全部记录、改密和因子重置。分别验证撤销浏览器信任与注销会话的效果。后端配置初值为绝对期限 30 天、空闲 7 天、每账号最多 10 条，均非 JWT 有效期。登录通知渠道和账号恢复责任人待确定。

<a id="history"></a>
## 附录　2026-12-26 调研与复核原始记录

以下按时间保留当时的代码观察、反例、估算与决策依据，编号、行号及“当前”均指对应历史快照。后续进展以正文第 5 节为准。历史 §9 指原 OIDC 方案的联合评估，现已移入本附录。

[联合评估与大厂对标](#research) · [阶段 A](#review1) · [F1–F5](#review2) · [六项复核](#review3) · [第三轮](#review4)

<a id="research"></a>
### 9. Web 登录增强联合评估（2026-12-26）

仅为候选方案，未批准实施。原企业 OIDC 试点范围不变。依据 batch-platform `d791174c6`、batch-console `7fb40b95d`、batch-toolkit `fee00cb` 源码。前端 [#576](https://github.com/pinpols/batch-console/pull/576) 在评估时开放，继续独立交付。认证变更从合入后的 main 拆分，使用独立开关和回退点。

#### 9.1 现状与优先级

- `Login.vue` 已声明 username/current-password。先验证真实浏览器首次保存、自动填充、改密及移动端，应用不持久化密码。无需开发自管密码库。
- `application.yml` 默认 JWT 2 小时、单会话开启，30 天是会话版本状态 TTL。local 为 8 小时且关闭单会话。实际部署可能覆盖配置。`ConsoleTokenCookieWriter` 按 JWT 有效期写 Cookie。前端 interceptorRetry 在 401 时尝试换票，`ConsoleAuthController.token` 要求仍已认证，不能依靠过期 JWT 恢复长期会话。
- `ConsoleLoginService` 在密码通过后清失败记录、推进 sessionVersion、签发 JWT，Controller 写 Cookie。引入 MFA 时，必须把完整登录成功处理推迟到所有必需因子通过后。首步不得挤掉旧会话。挑战只能用于指定账号、租户、流程与短时窗口，原子消费，分层限流。最终签发前重查账号、租户、角色、改密要求和策略。
- OttoK 的 `platform_client/mod.rs` 调用 login 后直接读取 me。启用强制 MFA 前须验证客户端能处理待验证状态，或明确拒绝旧版本并提示升级。不得给客户端开密码豁免。后端静态 console-login.html 仍按旧响应读取 accessToken、写 localStorage，与 withoutToken() 不符。需确认使用者并迁移或退役，未验证线上可达性或存在真实令牌落盘。

#### 9.2 交付切分

以下是单人有效开发日的初估，覆盖双仓实现、迁移、自动化与基本联调。假设复用现有 Redis、审计和密钥托管能力，不含客户端重构、真实 IdP 申请、生产变更窗口和外部评审。先验证关键依赖再承诺排期。

| 阶段 | 建议范围 | 估算 |
|---|---|---|
| A 会话与认证基础 | 统一登录完成与最近验证时间、撤销策略、浏览器填充验证、客户端契约盘点。先保留短会话 | 3–5 人日 |
| B Passkey 优先 | 个人中心管理多凭证、登录、敏感操作重验和丢失凭证恢复。先固定 HTTPS 域名试点 | 6–10 人日 |
| C TOTP 按策略 | 本地密码二步验证、恢复码和重置审计。强制 MFA 是首要目标时提前至 B 前 | 5–8 人日 |
| D 可信设备续期 | 有跨浏览器重启需求再做，默认不勾选。管理员与共享终端默认关闭 | 4–7 人日 |
| E GitHub OAuth 可选 | 企业 IdP 已可代理时优先走既有 OIDC。直接接入需第二套身份适配和显式预绑定 | 4–7 人日 |

A–C 约 14–23 人日，全做约 22–37 人日。可并行开展 RP 域名、IdP 和客户端验证。每阶段先约定 OpenAPI 与错误码，后端实现和回归后，前端运行 npm run gen:api、gen:api:check，再联调登录、/system/me、/m/account、中英文与会话拦截器。待验证响应必须与登录成功可区分，旧客户端不能把未完成认证当作已登录。

#### 9.3 安全边界与验收

1. Passkey 使用成熟 WebAuthn 实现，校验一次性 challenge、操作类型、RP ID、允许的 Origin、签名和用户验证。使用稳定不透明用户标识，保存凭证 ID、公钥和必要元数据，支持同步凭证，计数器异常按风险处理。生物特征留在设备。绑定、删除和恢复均须重新验证，最后一个可用因子不可无保护删除。验证跨设备、取消、错误域名和凭证丢失。[W3C WebAuthn](https://www.w3.org/TR/webauthn-3/)
2. TOTP 使用可轮换密钥加密种子，二维码由本地生成，未验证不启用。拒绝已成功使用的时间步，恢复码一次展示、仅存安全摘要、原子核销。限制尝试次数，重置后撤销旧会话并通知。明确允许用户验证的 Passkey 单独满足哪些策略，密码回退仍须满足 MFA，企业 SSO 或 GitHub 也不得绕过策略。[RFC 6238](https://www.rfc-editor.org/rfc/rfc6238#section-5.2)、[OWASP MFA](https://cheatsheetseries.owasp.org/cheatsheets/Multifactor_Authentication_Cheat_Sheet.html)
3. 保持短 JWT，活跃续期同时设置空闲与绝对上限。后台轮询、SSE、隐藏页不代表用户活动。跨重启如需持久凭据，独立使用 Secure、HttpOnly、受限 SameSite Cookie 和服务端可撤销记录，轮换、并发协调、防重放及 CSRF 校验。退出、改密、禁用、因子重置及新登录按单会话策略失效，Redis 不可用时拒绝新增长期授权。测试多标签、旧响应、到期、撤销与跨副本行为。[NIST 会话管理](https://pages.nist.gov/800-63-4/sp800-63b/session/)
4. 现有成功处理器要求 OidcUser、issuer 和 subject。GitHub OAuth App 需独立回调适配，校验 state、PKCE、固定回调地址，按提供方与稳定用户 ID 显式映射本地账号，权限仅取本地 RBAC。禁止邮件自动合并、默认赋权和向浏览器暴露第三方令牌。验证取消授权、未绑定、租户不符与网络中断。[GitHub 授权流程](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/authorizing-oauth-apps)
5. 先内部自愿试点，再分租户启用。回退先关新增绑定和长效续期、撤销受影响会话，保留既有因子验证与审计恢复路径。强制 MFA 后禁止直接回退到仅校验密码的旧版本。独立验证应急管理账号、客户端兼容及多副本恢复后再扩大范围。

当前仅完成静态评估。待确定首要目标、受信任域名、个人设备范围、恢复责任人与企业 IdP 能力。真实浏览器、认证器、客户端、IdP 及生产策略未验收。

#### 9.4 消费应用登录与恢复对标（2026-12-26）

范围为平台自有账号登录，依据官方支持文档与发布公告。未实测各地区账号，不从客户端体验推断服务端令牌期限、存储实现或风控算法。

| 平台 | 公开能力及边界 | 对 Console 的启示 |
|---|---|---|
| Apple | [Apple 账户双重认证](https://support.apple.com/en-us/102660)可通过受信任设备或号码接收验证码。[iCloud 网页](https://support.apple.com/en-euro/guide/icloud/mm281e3e7d/1.0/icloud/1.0)支持符合条件的 iPhone 或 iPad 扫码使用通行密钥。[恢复联系人](https://support.apple.com/en-us/102641)可提供恢复码，不能访问本人账户。 | 优先试验浏览器原生跨设备 Passkey。企业恢复由受审计的管理员流程承担，协助者不能代登录。 |
| X | [移动端 Passkey](https://help.x.com/en/managing-your-account/how-to-use-passkey)与密码入口并存。[双因素验证](https://help.x.com/en/managing-your-account/two-factor-authentication)支持验证器、安全密钥及受限短信，提供备用码。[会话管理](https://help.x.com/en/managing-your-account/connect-or-revoke-access-to-third-party-apps)支持单独退出和退出其他会话。 | 区分已绑定凭证、可信设备和活跃会话。单会话模式先提供当前会话详情与撤销，无须为设备列表放开并发登录。 |
| Facebook | [移动端 Passkey](https://about.fb.com/news/2025/06/introducing-passkeys-facebook-easier-sign-in/)使用设备验证，可保留密码等入口。[Meta Account](https://about.fb.com/news/2026/04/meta-account/)逐步整合多个应用的登录和安全设置。 | 一个安全中心管理多种凭证。网页和 OttoK 统一认证策略，各自持有会话，禁止通过深链传递 Cookie 或令牌。 |
| Instagram | [登录请求](https://about.fb.com/news/2021/07/keeping-instagram-safe-and-secure/)支持在启用双因素认证后从已有设备核对陌生设备、位置并批准或拒绝。[Meta Account 公告](https://about.fb.com/news/2026/04/meta-account/)将通行密钥扩展至 Instagram，分批推出。 | 先提供新设备通知、登录活动和异常处置。推送批准依赖安全绑定和请求关联，暂缓自建。 |

**对 §9.2 的调整建议**：阶段 A 明确登录、敏感操作重验和账号恢复三条路径。服务端记录认证时间、方法、会话归属与撤销状态，禁止普通续期更新强认证时间。阶段 B 同步验收备用凭证和设备丢失恢复。对修改角色、重置因子、批量重跑等操作，由后端单独裁决是否重验，参考 [GitHub 的敏感操作确认](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/sudo-mode) 和 [阿里云 RAM 操作保护](https://help.aliyun.com/zh/ram/user-guide/set-up-user-operation-protection)。共享终端禁止长期保持登录，管理员优先采用抗钓鱼凭证，参考 [Microsoft Entra 管理员策略](https://learn.microsoft.com/en-us/entra/identity/conditional-access/policy-admin-phish-resistant-mfa)。此处为设计建议，未改变现行策略或批准社交登录接入。

<a id="review1"></a>
### Console 认证阶段 A 方案与代码复核（2026-12-26）

阶段快照。后端 d791174c6、前端 228f3616c 的 feature/auth-foundation-stage-a 未提交工作区，OttoK fee00cb。对照[联合方案 §9](#research)复核密码、OIDC、换票、能力发现、账号卡片和客户端兼容。代码仍在并行修改，以下按观察时点区分当前缺陷和后续准入条件。

#### 当前结论

保留 ConsoleSessionCompletionService、HttpOnly Cookie、后端 RBAC 及 OpenAPI 生成链路。已接入的平台会话元数据适合展示登录来源。引入敏感操作重验前，还需明确认证强度、证据来源和有效期。

| 编号 | 观察与影响 | 建议与验收 |
|---|---|---|
| A1 已解除 | 前端 MyAccount.vue:244 引入 AccountSecuritySessionCard.vue，后者第 52 行导入不存在的 @/utils/format。16:14 定向 Vitest 在模块加载时报错，零用例执行。 | 并行开发已改用 src/utils/datetime.ts 的 fmtDatetime，16:17 组件重跑 1/1 通过。建议再补时区和缺失时间用例。 |
| A2 高 | ConsoleOidcAuthenticationSuccessHandler:110 构造三字段 principal，ConsoleAuthApplicationService:198–203 用回调时间补 authenticatedAt。OpenAPI 19690 将其描述为最近强认证时间。已有 IdP 会话静默回跳无法证明用户刚验证。ConsoleJwtService:340–353 将旧票据缺失字段推为签发时间与 pwd，前端卡片也默认 pwd。源码确认语义不一致，未发现本阶段据此放行敏感操作的证据。 | 分开平台会话创建时间、身份提供方认证时间和已满足本地重验策略的时间。缺失为未知，换票不得更新强认证时间。仅使用可信 IdP 提供且经校验的 auth_time、acr、amr，按策略映射。回归静默 SSO、旧 Cookie、普通密码和连续换票。 |
| A3 中 | ConsoleAuthApplicationService:160–174 返回环境开关，卡片 20–43 与当前会话并列展示“已启用”。用户尚未注册凭证时也可能看到该状态。 | 明确区分平台支持、本人已绑定、本次已使用。公开接口只返回实际可用能力，个人信息从受保护接口获取。测试平台开而用户未绑定、已绑定未使用、接口失败。 |

#### 下一阶段的准入条件

- **A4 登录完成状态**。当前只返回 AUTHENTICATED。OpenAPI authStatus 为可选字符串，成功响应必含角色等字段。前端 src/api/auth.ts:139–150 未分流，stores/auth.ts:105–130 按成功写会话标识，OttoK platform_client/mod.rs:155 起直接请求 me。先定义完成与待验证两种独立响应，旧客户端遇到挑战应明确停止。待验证不写正式 Cookie、不推进会话版本、不建立已登录 UI。拒绝未知状态，覆盖取消、过期、重复确认和旧版本兼容。
- **A5 敏感操作重验**。参考 GitHub 的临时重验窗口，优先覆盖角色提升、因子重置、生产批量重跑。服务端检查租户、账号、会话、操作范围及认证强度。独立区分会话过期和需要重验，避免触发 src/api/interceptors.ts:497–513 的 401 换票与原请求重发。写操作重验后重新核对目标及权限，由用户确认再提交。换票当前调用 nextSessionVersion，启用滑动续期前需验证多标签并发、注销与迟到响应。
- **A6 恢复与设备**。借鉴 Apple 的跨设备凭证与恢复分工、X 的会话撤销、Meta 的统一安全设置、Instagram 的陌生设备提醒。优先支持备用凭证、一次性恢复码、受审计的管理员恢复、恢复后通知与撤销。设备、凭证与活跃会话独立建模。维持默认单会话，长期登录与推送批准暂缓。Web 和 OttoK 共用策略，分别完成授权。

协议依据：[OpenID Connect Core](https://openid.net/specs/openid-connect-core-1_0.html#IDToken)、[RFC 8176](https://www.rfc-editor.org/rfc/rfc8176.html)、[NIST 会话管理](https://pages.nist.gov/800-63-4/sp800-63b/session/)。ConsoleAuthMethod 中 oidc、passkey、totp 等按本地标识记录，避免将它们直接当成外部标准值或按数量判断强度。各平台公开资料见联合方案 §9.4。

#### 复核证据与限制

- 前端 npm run gen:api:check、check:i18n 通过。登录、会话、拦截器等 Vitest 8 文件 52 项通过，安全卡片修正后另跑 1 项通过。
- 后端早期 Surefire 报告中的 3 个 Mock 签名错误和 2 个测试初始化错误已在并行改动后消失。使用 Maven initialize surefire:test 对现有编译产物执行认证应用、过滤器、JWT、登录、会话完成、控制器与 OIDC 成功处理器共 7 类，67 项通过。另起的 test 生命周期在 588 个测试源文件编译阶段持续超过 5 分钟，已停止该重复编译，不计完整构建通过。
- 本轮无真实 IdP、浏览器认证器、跨设备与多副本联验。未验证生产配置、完整构建或端到端 MFA。建议先收口 A2、A3，再开放后续能力。

<a id="review2"></a>
### 登录与个人中心认证流程复核（2026-12-26）

17:12–17:16 本地阶段快照。前端 228f3616c、后端 d791174c6 的 feature/auth-foundation-stage-a 未提交改动，兼看 OttoK fee00cb 的未提交登录分支。承接[阶段 A](#review1)与[联合方案 §9](#research)。范围为登录状态转换、Cookie 写入协调、个人中心状态与生命周期。未做密码学实现审计或生产验收。

#### 需优先修正

1. **P1 F1 登录离页后仍提交会话**。前端 Login.vue:380–415 先执行 completeAuthPayload 再判断 active。挂起 MFA 请求、卸载组件、返回模拟成功，提交函数调用 1 次，预期 0 次。stores/auth.ts:126–144 会更新登录标志、共享版本和工作租户。Passkey 同结构，源码确认。返回按钮也未使当前操作失效。建议在调用前检查活跃状态、登录尝试编号及账号会话版本；将 MFA、Passkey 完成接口纳入 authCookieLock.ts 的 Cookie 写入协调。对已经发出的请求核对服务端会话与页面一致性，不能仅跳过路由跳转。
2. **P1 F2 一次性验证码挑战重复提交及失败恢复**。Login.vue:104–118、385–399 同时监听表单 submit 和 keyup.enter。临时组件测试按序发送两个事件，首请求在途时 verifyLogin 调用 2 次。未验证所有浏览器原生事件顺序。ConsoleLoginService:133–142 先消费挑战再校验验证码，ConsoleAuthChallengeStore:84–102 会移除挑战。模拟 401 拒绝后页面仍停留在该挑战，Vue 收到 1 次未处理异常。interceptorRetry.ts:54–57 未把 MFA 纳入登录入口，interceptors.ts:481–485 在未登录时静默处理此类 401。建议单提交入口、请求互斥，区分失效、网络结果未知与取消；明确失败后重新获取挑战，给出可操作提示，不重放旧请求。
3. **P1 F3 离页后重新展示绑定密钥和恢复码**。DefaultLayout.vue:37–49 缓存 MyAccount。AccountSecurityFactorsManager.vue:135–137、219–276、296 仅在局部操作中清理。用 KeepAlive 分别模拟绑定中和发放恢复码后离页，返回均能读到原测试值。失活、身份切换、主动关闭时清理，阻止迟到响应重新填充；提供明确的“已保存并关闭”操作。仅证实组件内缓存，未证明持久化或跨用户访问。

#### 状态与反馈

4. **P2 F4 绑定状态矛盾**。MyAccount.vue:244–252 同时挂载两组件。模拟已有一把 Passkey 且 TOTP 启用，管理区显示已启用，上方卡片仍有两行“未绑定”。AccountSecuritySessionCard.vue:124–146 固定标签，管理区 146–158 又将查询失败折算为空或 null。建议由同一账号状态源供两组件读取，加载中、失败、未绑定分别展示，变更后同步刷新。
5. **P2 F5 重验提示未覆盖 403**。Axios 模拟响应使用相同 STEP_UP_REQUIRED，401 返回 stepUpRequired=true，403 标记缺失。interceptors.ts:522、572 只在 401 内调用识别器。统一在普通权限提示前处理两种约定响应，保留普通 403 行为。未发现 403 自动重放。

#### 上轮进展与证据

A1 仍通过。A2 已拆分时间与强度，未知方式不再默认显示密码，OIDC 缺认证时间保留空值。A3 仍见 F4。A4 已分流 MFA_REQUIRED，OttoK 对明确待验证状态停止获取 me，尚未实测旧客户端。A5 见 F5，实际敏感操作闭环仍待验。A6 见 F3。

本轮 npm run gen:api:check、check:i18n 通过。登录、会话、拦截器、WebAuthn 工具与会话卡片定向 Vitest 共 14 文件 102 项通过。另用临时组件及 Axios 桩执行上述反例，测试夹具未保留。后端查看工作区既有 Surefire 报告，未重新执行 Maven、数据库迁移、真实 IdP、硬件认证器、OttoK 或跨标签浏览器验收。建议将反例转为正式回归，F1–F3 通过后再扩大试点。

<a id="review3"></a>
### 登录认证 F1–F5 双仓二次复核（2026-12-26）

17:31 本地阶段记录，承接[上轮复核](#review2)。前端 228f3616c、后端 d791174c6 加各自 feature/auth-foundation-stage-a 工作区改动。范围为登录、个人中心、验证码确认及会话协调。仅记录评审，建议暂缓扩大试点。

#### 已复现的遗漏

1. **P1 F5 相邻路径，错误验证码触发重复提交**。ConsoleTotpController.java:49–54 调用 ConsoleTotpService.java:101–103，返回 UNAUTHORIZED，按 ResultCode 和 ConsoleApiExceptionHandler.java:109 映射为 401。已登录状态下用 Axios adapter 模拟该响应及成功换票，观察到 confirm → token → confirm。interceptors.ts:522–545 对明确 STEP_UP_REQUIRED 的 401 和 403 已正确阻止重放，普通 401 仍走换票。建议业务校验失败提供独立错误码，前端对因子写入禁用自动重发。回归应断言只调用一次，未证明后端重复写入。
2. **P1 F1/F2 验证中返回后登录不可用**。Login.vue:129、196、385–415。模拟 MFA 在途时点击返回，再返回成功。会话提交和跳转均为零，密码按钮仍 disabled。取消增加版本号，旧 finally 不再释放 loading。建议验证在途时禁用返回，或由取消动作释放本次忙态并核对服务端会话。原重复提交与失败后清空挑战的用例已通过，后端 ConsoleLoginService.java:133 起仍按一次性挑战处理。
3. **P2 F4 旧数据覆盖最新状态**。useAccountSecurityState.ts:40–85、101–125。卡片与管理区已共享状态，能区分失败与未绑定。挂起全量查询，单项刷新先得到一把 Passkey 与已启用 TOTP，旧响应后到后变为零把与未启用。建议两个因子各自维护请求序号，全量和局部刷新共用对应序号，保留账号级失效检查。

#### 源码发现与验收边界

- **P1 后端绑定状态并发**。ConsoleTotpService.java:77–83、92–106 与 ConsoleTotpMapper.xml:23–43。确认读取待绑定记录后，激活只按租户与账号更新，未匹配读到的待绑定版本，也未检查影响行数。若另一窗口已重新发起绑定，确认可能作用于新记录。建议按待绑定版本与未启用状态条件更新，仅命中一行才签发恢复码，发起绑定也要防止覆盖已启用记录。需数据库并发验证。
- **P1 F1 会话写入协调**。组件已在提交前检查是否离页。ConsoleAuthController.java:92 和 ConsolePasskeyController.java:97 都写 Cookie，authCookieLock.ts:10–14、58 仍只覆盖 login、logout、token。两个 verify 入口应纳入相同协调机制，实测跨标签登录与退出后页面和服务端身份是否一致。
- **F3 主路径已修，弹窗待补**。AccountSecurityFactorsManager.vue:249–275、350–364 已清理失活状态并阻止迟到 setup 回填。280–301 在密码提示结束后才取版本，309–321 也未在弹窗返回后复核身份。建议在打开前记录账号与生命周期，每次确认后再判断，补切换身份和失活期间弹窗返回的测试。
- **F5 联验待补**。当前 batch-console-api 与 batch-common 主源码检索仅见 STEP_UP_REQUIRED 响应常量，未确认真实业务端点触发。前端模拟用例通过。

#### 验证记录

前端 gen:api:check、check:i18n 通过，定向 Vitest 16 文件 106 项通过。另做 3 个临时模拟用例复现上述遗漏，夹具已清理。后端 Maven 离线 initialize surefire:test 选取 9 个测试类，73 项通过，复用已有编译产物，已核对相关 Java 源码和 class 时间。未做全量重编译、数据库迁移、真实浏览器多标签、硬件 Passkey 或真实服务联验。下一步优先补上述失败用例与数据库并发测试，再执行端到端验收。

<a id="review4"></a>
### 登录与认证因子第三轮复核（2026-12-26）

17:40 本地阶段快照。前端 228f3616c 和后端 d791174c6 加 feature/auth-foundation-stage-a 未提交差异。追踪[上轮六项](#review3)，五项原场景通过，一项部分修复。仅记录评审。

#### 待处理

1. **P1 绑定并发只修复了确认方向**。ConsoleTotpService.java:77–85 先查状态再写，ConsoleTotpMapper.xml:23–33 的冲突更新仅限定租户，会把 enabled 写为 FALSE。用内存 SQLite 简化表和 Mapper 原 SQL（替换参数占位符）顺序模拟事务交错。第二次发起读取未启用 A，确认 A 命中 1 行并启用，第二次发起继续写 B 命中 1 行，结果为未启用 B。旧确认 A 此时命中 0 行，说明确认侧条件有效。建议冲突更新也限定未启用，服务检查受影响行数，未写入时返回冲突且不返回新绑定资料。补 PostgreSQL 双事务双顺序测试，确保已完成绑定保留。尚未实测 PostgreSQL 锁与事务。
2. **P2 TOTP 状态未知时仍允许发起绑定**。AccountSecurityFactorsManager.vue:54–68、269 起。两个临时组件用例均失败，挂起首次状态查询显示未绑定并可启用，查询失败也显示启用。建议仅在状态 loaded 且 enabled 明确为 false 时开放，处理函数也复核，失败提供重试。
3. **P2 关闭 TOTP 后的会话处理与提示不一致**。ConsoleTotpService.java:136 调用 nextSessionVersion。ConsoleSessionRegistry.java:108–111 在单会话关闭时直接返回，application-local.yml:59 采用这一配置，zh-CN.ts:1170 仍承诺旧会话失效。默认配置开启时 ConsoleJwtService.java:426–429 会拒绝旧版本，管理组件 345–349 却继续用原会话查询状态。建议明确撤销策略，按实际结果重新登录或刷新，避免失效后继续读取。源码推断，待分别联验。

#### 已通过的原场景

- 验证码错误改用 400，认证因子写请求收到 401 也不自动重发。authStageA.test.ts 有回归。
- MFA 返回释放忙态，迟到响应不会跳转。Login.mfa.test.ts 有回归。
- 全量与单项刷新共用各因子独立版本，原乱序用例通过。
- MFA 和 Passkey 登录验证均进入 Cookie 写锁，模拟锁超时均未发送请求。真实浏览器多标签一致性待验。
- 恢复码重置和关闭 TOTP 的密码弹窗跨 KeepAlive 离页返回后均未继续写入。

#### 验证

前端类型检查、API 漂移和 i18n 检查通过，Vitest 定向 16 文件 109 项通过。另跑临时用例 7 项，5 项通过，2 项失败，已清理。后端离线 initialize surefire:test 复用编译产物，9 类 73 项通过，未覆盖 Mapper 并发。未执行全量构建、真实认证器或线上联验。合并前优先修复并发更新并补数据库回归。
