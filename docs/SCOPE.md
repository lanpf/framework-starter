# framework-starter 职责与公开契约

本文是 `framework-starter` 工程的项目文档入口，维护对外能力、协作契约、保证与限制；服务工程按需引用 starter。修改任何 `framework-starter-*` module 前先阅读本文，涉及内部依赖、配置绑定或装配机制时继续阅读 [TECH.md](TECH.md)。

## 工程职责

`framework-starter` 将 `framework-*` 契约适配到 Spring Boot 和具体技术栈，提供条件化、可替换、最小侵入的自动配置。

## 不负责

- 服务领域模型与业务规则：由各业务服务工程负责。
- 运行时技术组合选择：由服务工程的 boot module 装配负责，starter 只提供条件化能力。
- 具体持久化技术的 DO、DO 转换 mapper 与 repository 实现：由服务或独立技术适配 module 提供。

## 协作契约

- 本工程消费 `framework-*` 契约完成适配：契约语义、稳定性与变更节奏以 framework 工程为准，需要新契约或契约变更时在两侧同步更新；对应内容见 [framework 职责文档](../../framework/docs/SCOPE.md)，此处不复制。

## 交付范围

接入时先按[使用方依赖](#使用方依赖)选择模块，再核对以下边界。

| 接入点 | 使用方责任 |
| --- | --- |
| [发号](#framework-starter-id-cosid)与[分布式锁](#framework-starter-lock-redis) | 配置生成器、节点分配、Redis 和应用命名空间，按业务执行时间选择租期 |
| [事件存储](#framework-starter-domain-eventstore)与[可靠发布](#framework-starter-outbox) | 实现数据库映射和事务、认领与回收契约，配置扫描调度并保证消费幂等 |
| [消息投递](#framework-starter-message-rabbitmq) | 提供中间件、必要插件和运行参数，处理消费故障 |
| [Web 适配](#framework-starter-webmvc)与[日志](#默认日志边界) | 管理请求信任边界、日志采集、留存及访问控制 |
| [方法审计](#framework-starter-audit-actuator) | 提供可信操作者、受控仓库和告警，审核字段选择，通过 Spring 代理调用同步方法 |

其余适配能力见[模块清单](../README.md#模块地图)。版本及迁移见[技术基线](TECH.md)。

## 使用方依赖

在使用方的 `dependencyManagement` 中导入同版本的 `com.cloud:framework-dependencies` 和 `com.cloud:framework-starter-dependencies`，再按需声明无版本号的 `com.cloud:framework-starter-*`。前者管理基础契约和技术栈版本，后者仅管理下列 13 个生产 starter。测试模块不发布。正式发布前检查项目版本、导入的 BOM 和解析后的依赖树，禁止使用 SNAPSHOT。

各 starter 传递所需的 framework 契约。第三方 API 由使用方在编译和运行时提供，具体坐标见各模块 POM 的 `provided` 声明。使用方可通过已选的 Spring Boot 技术栈提供这些库，直接使用其 API 时应直接声明对应依赖。所有模块均使用 `spring-boot-autoconfigure` 和 Spring Context。Lombok、`mapstruct-processor`、`lombok-mapstruct-binding` 只用于构建 starter，无需在消费端运行时引入。

| 模块后缀 | 使用方提供的技术能力及条件 |
| --- | --- |
| audit-actuator | Spring AOP、SpEL、SLF4J、`spring-boot-actuator`、`jackson-annotations` 和 `micrometer-core`。HTTP 动作解析另需 `spring-web`。 |
| autoconfigure | Jackson Databind、`jackson-datatype-jsr310`、`spring-web` 和 `spring-data-commons` 提供日期转换及 Jackson 定制。 |
| domain-eventstore | SLF4J。默认存储还需 `mapstruct`、Jackson Databind，以及使用方提供的发号器和仓库。 |
| id-cosid | `cosid-core` 及使用方配置的 `IdGeneratorProvider`。 |
| lock-redis | Jakarta Validation、Hibernate Validator。默认使用 `spring-integration-redis` 和 `spring-data-redis`，选择 Redisson 时提供 `redisson` 和 `redisson-spring-boot-starter`。 |
| message | `spring-messaging`、Jackson Databind 和 SLF4J。可选 FastJSON 转换器由使用方提供。 |
| message-rabbitmq | `spring-rabbit`、`spring-amqp`、Spring Messaging、Spring TX、Jackson Databind、Jakarta Validation、Hibernate Validator 和 SLF4J。仅应用侧 consistent-hash 选择器需要 Guava。可选监控需 `micrometer-core` 和 `micrometer-observation`。 |
| outbox | Jakarta Validation 和 SLF4J。可靠模式另需 Spring TX、Spring Retry、Spring AOP、`mapstruct`、Jackson Databind 和实现 `OutboxClaimRepository` 的仓库。可选指标需 `micrometer-core`。 |
| persistence-jpa | Hibernate ORM 的 `hibernate-core`。 |
| persistence-mybatisplus | `mybatis-plus-annotation`、`mybatis-plus-extension` 和 `mybatis-plus-jsqlparser`。 |
| scheduler-xxljob | `xxl-job-core` 和 Jakarta Validation。启用时提供 namespace 解析及管理端配置。 |
| webmvc | `spring-webmvc`、Servlet 容器及其 Jakarta Servlet API、Jakarta Validation 和 SLF4J。 |
| webflux | `spring-webflux`、`reactor-core`、Jakarta Validation 和 SLF4J。 |

配置绑定或请求校验需要可用的 Bean Validation 实现。例如 Outbox 在 direct 模式也会校验配置，使用方可提供 `hibernate-validator` 和默认消息插值所需的 Jakarta EL 实现（如 `tomcat-embed-el`）。版本管理不会自动引入运行时实现，也不会提供连接、事务或业务配置。

## 模块能力

### `framework-starter-bom`

- 管理工程内除自身外的全部 starter module 版本约束，不承载运行时代码。

[模块目录](../framework-starter-bom/)

### `framework-starter-dependencies`

- 聚合导入 `framework-starter-bom`，作为服务工程统一引入的版本管理入口。

[模块目录](../framework-starter-dependencies/)

### `framework-starter-autoconfigure`

- 提供日期时间格式转换、`spring.jackson.module.java-time.*` 格式配置与 namespace 解析。
- namespace 未显式配置时使用 `spring.application.name`，仍不可用时使用 `application`。
- 提供统一资源 Key 解析能力，使用方传入业务键段，由命名解析能力确定最终资源名。

[模块目录](../framework-starter-autoconfigure/) · 基础契约 [`framework-core`](../../framework/docs/SCOPE.md#framework-core)

### `framework-starter-audit-actuator`

默认关闭。升级已开启扫描的应用时，须同步提供主体解析器和写入通道。[技术设计](TECH.md#actuator-方法审计)

- `framework.audit.enabled=true` 装配同步方法审计。启动时将 `@Audit` 编译成按方法缓存的 `AuditDefinition`。HTTP 方法可从具名映射补齐 `action`，返回类型 Profile 提供缺省的返回失败判定及载荷字段。
- 方法执行前解析可信操作者和可选的关联标识，并冻结审计入参。方法正常返回时按 `returnFailureWhen` 选择 `onReturnSuccess` 或 `onReturnFailure`。抛异常时直接使用默认异常规则，从归一化后的 `BaseException` 取出错误字段。
- 每次调用在所走的终态分支组装一条 `AuditRecord`。Actuator 写入适配器沿用记录的操作者和时间，以 `resourceType.action.outcome` 生成 `type`，并将记录的 `payload` 用作 `AuditEvent.data`。其中包含 `input`、`output` 和有值时的 `correlationId`。
- 写入通过 `AuditEventRepository` 确认。方法执行后的审计构造或写入发生普通异常时，故障处理保留原业务结果。Error 继续传播。

- 可注册 `AuditFailureHandoff` 同步交接构造或写入失败的记录。需要可靠交接的应用必须启用 `framework.audit.handoff-required=true`，缺少交接 Bean 时启动失败。注册后每次调用的主写入载荷会多出 `auditDeliveryId`，用于与交接通道去重。不注册且沿用默认配置时，故障仅上报日志和指标，无法保证补写。

[接入示例与验证](../framework-starter-tests/framework-starter-audit-actuator-test/docs/MethodAuditIT.md) · [审计失败交接与消费方迁移](TECH.md#审计失败交接与消费方迁移)

应用须提供唯一可注入的 `AuditPrincipalResolver`，从认证上下文返回非空白的稳定标识。默认写入器需要 `AuditEventRepository`，也可提供 `AuditRecorder<AuditRecord>` 替换它。缺少必需 Bean 时启动失败。没有可信主体、动态动作或资源类型无效、输入快照失败时，业务方法不执行。

使用 `-parameters` 编译含具名参数的声明。仅支持启动扫描完成后通过 Spring 代理调用的公开同步方法。自调用、手工创建的对象和直接注册的原始单例不受代理保护。不要使用 final 类或方法、异步及响应式入口。

只选取必要的安全字段。默认遮蔽常见敏感键和文本中的部分隐私格式。业务特有标识可通过 `AuditValueProtector` 补充保护，不能依赖格式匹配识别任意隐私。主体、动作、资源、关联标识和公开错误消息也必须适合审计。生产环境需接入有确认能力的受控仓库及指标报警，内存仓库只用于测试。

[模块目录](../framework-starter-audit-actuator/) · 基础契约 [`framework-audit`](../../framework/docs/SCOPE.md#framework-audit)

### `framework-starter-id-cosid`

- 提供 CosId 发号适配；使用方须提供发号配置及 provider，缺失 generator name 时快速失败。JDBC、Zookeeper 等运行时能力由引用方显式选择，starter 不强绑定具体存储。

[模块目录](../framework-starter-id-cosid/) · 基础契约 [`framework-id`](../../framework/docs/SCOPE.md#framework-id)

### `framework-starter-lock-redis`

- Redis 分布式锁装配，`framework.lock.redis.provider` 选择 `spring-integration`（默认）或 `redisson`。
- 使用方提供等待时间和业务锁键段；两种 provider 均规范化键段并只注入一次 namespace。namespace 优先 `framework.lock.redis.namespace`，回退 `spring.application.name`、`application`。
- `lease-time` 统一表示首次或固定 TTL；开启 `auto-renewal` 时两种 provider 均支持续期，关闭时均使用固定 TTL 到期释放。
- Redisson watchdog 超时须与 `lease-time` 一致，启动时校验；两种 provider 锁数据结构不同，运行期不得混用。
- `LockExecutor` 只管理锁内执行边界：锁保护数据库工作时，由调用方先获取锁、再开启事务，事务提交或回滚完成后才释放锁；方法返回不代表事务完成，存在外层事务或代理时需自行验证真实的事务边界。

[模块目录](../framework-starter-lock-redis/) · 基础契约 [`framework-lock`](../../framework/docs/SCOPE.md#framework-lock)

### `framework-starter-domain-eventstore`

- 提供技术中立的 `DomainEventEnvelope`、持久化 repository/mapper 契约和默认编排。
- `domain-event.store.mode` 选择 `default`（默认，`DefaultDomainEventStore` 持久化）或 `noop`（只记录日志）。
- default 模式在写入时通过 `domain_event` ID 空间分配全局唯一、趋势递增的持久化记录标识；事件发生时间保留绝对时间语义。
- 具体数据库 repository 实现由服务或独立技术适配 module 提供。
- noop 模式面向开发联调与无存储降级场景，按实例限频记录忽略数量；生产高频场景应选择 default 实现或自行替换 Store。

[模块目录](../framework-starter-domain-eventstore/) · 基础契约 [`framework-domain`](../../framework/docs/SCOPE.md#framework-domain)

### `framework-starter-message`

- 提供 ByteArray、String、Jackson 与可选 FastJSON 消息转换能力，沿用使用方的 Jackson 配置。
- 可选 FastJSON 注册失败仅记录 WARN，不阻断启动。

[模块目录](../framework-starter-message/) · 基础契约 [`framework-message`](../../framework/docs/SCOPE.md#framework-message)

### `framework-starter-message-rabbitmq`

- 提供 RabbitMQ 消息发送、消费、分区与延迟能力，沿用使用方的连接和基础设施配置。
- 生产者可靠性 `framework.rabbitmq.producer.reliability-mode` 选择 `transaction` 或 `publisher-confirm`，未配置时保持 Spring Rabbit 原生行为；publisher-confirm 支持单条与批量等待确认，`confirm-timeout` 控制每次等待上限。
- `framework.rabbitmq.producer.confirm-timeout`（默认 5 秒）与 `framework.rabbitmq.delayed.tick-duration`（默认 1 秒）均至少为 1 毫秒。升级前请检查亚毫秒配置，低于下限会导致启动失败。
- 消费者可靠性仅在显式选择 `transaction` 时增强，未配置保持原生行为。
- 分区消息通过 `routing-mode` 区分应用侧 `selector`（`hash` 默认 / `consistent-hash`，后者需要 Guava，缺失即启动失败）与 RabbitMQ `consistent-hash-plugin` 路由。
- 分区消费每个 queue 使用 Single Active Consumer；单 queue 消费者并发固定为 1，prefetch 由 `framework.rabbitmq.partitioned.listener.prefetch` 配置；支持 `simple` 与 `direct` container，dead-letter 开启时被拒消息不重回队列。
- 延迟消息使用二进制分层 TTL + DLX，不依赖延迟插件，也不与分区消息组合；`tick-duration` 为最小延迟精度，`levels` 决定最大 tick 数；默认 quorum queue + at-least-once dead lettering，业务消费者保持幂等。
- 分区与延迟拓扑在启动完成初始化时声明。

[模块目录](../framework-starter-message-rabbitmq/) · 基础契约 [`framework-message`](../../framework/docs/SCOPE.md#framework-message)

### `framework-starter-outbox`

- 提供技术中立的 `IntegrationEventOutboxEnvelope`、持久化 repository/mapper 契约和 `direct`、`reliable` 两种模式。
- `framework.outbox.integration-event.mode`：`direct` 为默认，直接调用 publisher 不存储状态；`reliable` 先持久化再异步发布。
- reliable 模式：调用方须将业务写入与 Outbox 追加放在同一个开启同步的 Spring 本地读写事务中。无实际事务、只读或同步未开启时，在映射和入库前拒绝。仅在提交后发送 signal，回滚不发送。提交后 signal 派发失败会记录告警，已提交的记录由补偿扫描接管。即时重试支持 retry/no-retry 异常类型及 fixed、uniform-random、exponential、exponential-random 退避，fallback 扫描兜底；signal、即时重试和 fallback 均以 `batchId` 为单位。
- 两种模式都在发送或入库前用 `IntegrationEventValidator` 校验整个批次。批次不能为空，事件必须满足[集成事件契约](../../framework/docs/SCOPE.md#framework-message)，同一批次的聚合类型和 ID 必须一致。任一事件无效时整批拒绝，不发送、不落库、不触发 signal。
- 仓库升级时必须实现仅查询元数据的 `prepareClaim`。补偿仓库在分页前按整批排除混合状态、重试次数和令牌不一致的记录，避免异常数据长期占据首页。异常数据保留供人工核对，详见[仓库迁移](TECH.md#可靠-outbox-仓库迁移)。
- reliable 模式入库时记录 `batchId` 和 `batchSequence` 保持批内顺序，数据库状态整批从 `PENDING` 推进到 `PUBLISHING`、`PUBLISHED`。
- 发布端口优先使用 `PartitionedOperations`，以 `aggregateType` 作为 destination、`aggregateId` 作为 partition argument；缺少消息端口时，只有 direct 模式允许日志型 no-op publisher 用于联调。默认 reliable 发布器会拒绝 no-op，使用方也可提供能确认发布结果的自定义 `IntegrationEventPublisher`。
- 通用 `IntegrationEventPublisher.publishAll` 接受跨聚合、跨目的地的事件。分区发布器先校验整批事件，再按输入顺序逐条发送。RabbitMQ 需要 `publisher-confirm`，每条确认后再发下一条。发送异常立即传播，已发事件不会撤回。不同队列之间不保证消费顺序。
- 可靠模式重放前按整批核对事件标识、类型、聚合类型、聚合 ID 和原始发生时间。可注册 `HistoricalEventReader` 读取已改名的事件或旧字段。时间精度损失也会导致拒发，升级前请按[历史事件重放](TECH.md#历史事件重放)核对存量。升级前应核对存量事件的必填字段及目的地配置，部分成功后的重试可能再次发送已确认的事件。大批次应评估逐条确认的总耗时与发布租期。
- reliable 的发布、认领和补偿在业务事务之外执行。每次认领都生成唯一令牌，过期回收后旧令牌无法更新新持有者的状态。只有存储状态受令牌保护，已交给消息系统的请求仍可能重复送达。
- 使用方在事务外定期调用 `IntegrationEventOutboxFallbackPublisher.publish(batchSize, maxRetryCount)`，两个参数均须为正数。每次先回收过期认领，再扫描待发布批次。每个阶段最多处理 `min(batchSize, recovery.max-batch-size)` 个批次。所有实例应使用一致的重试上限。补偿失败或租约过期各消耗一次次数，达到上限后进入 `FAILED`，由使用方告警、核对和处置。
- `framework.outbox.integration-event.recovery` 下的 `publishing-timeout` 默认 300000 毫秒，`max-batch-size` 默认 100，`max-run-millis` 默认 60000 毫秒。扫描预算从首次查询前开始计算，跨批次共享。每次发送前同时核对剩余租约和补偿预算，不能中断在途数据库操作或消息确认。请另设数据库和消息确认超时。
- 同一前缀下 `max-events-per-batch` 默认 100，限制 reliable 单批事件数量。新批超限在映射、写入前整批拒绝。存量超限批次标为 `FAILED/BATCH_TOO_LARGE`，不拆分。下调重试上限后，补偿扫描将已达到新上限的待发布批次转为 `FAILED/RETRY_LIMIT_REACHED`。两种情况均保留原重试次数，升级前应先核对存量。
- `send-reserve-millis` 默认 5000 毫秒，须非负且严格小于租约和扫描预算。建议覆盖单次确认超时、网络开销与状态提交余量。旧配置中任一预算不大于 5000 毫秒时，须同步调整参数。自定义可靠发布器须支持按顺序逐次执行单元素 `publishAll` 并返回确认。[仓库迁移与恢复语义](TECH.md#可靠-outbox-仓库迁移)
- 事件发生时间和 outbox 的创建、发布、失败等状态时间均使用绝对时间；状态时间支持替换时钟，默认 UTC 系统时钟。
- 具体数据库 repository 实现由服务或独立技术适配 module 提供，starter 不绑定 JPA、MyBatis 等持久化技术。
- 消费侧约定：消费者完成消费的去重记录必须与本地业务写入在同一事务内原子提交；非事务的外部副作用需配套可恢复的幂等协议。starter 侧重放（signal 丢失、PUBLISHING 超时回收）按 at-least-once 投递，安全性依赖上述幂等约定。

[模块目录](../framework-starter-outbox/) · 基础契约 [`framework-message`](../../framework/docs/SCOPE.md#framework-message)

### `framework-starter-persistence-jpa`

- 为 JPA 表名应用 `framework.persistence.naming` 的前缀和后缀。默认 `_d_o` 保留普通单词 `todo`，识别 `OrderItemDO`。升级前请[核对物理表名](TECH.md#持久化表名升级核对)。

[模块目录](../framework-starter-persistence-jpa/) · 基础契约 [`framework-persistence`](../../framework/docs/SCOPE.md#framework-persistence)

### `framework-starter-persistence-mybatisplus`

- 分页按 `framework.persistence.database` 显式指定数据库类型，不支持的类型启动即失败；对 SQL 中的表名按字面去后缀并补前缀。与 JPA 共用配置时，使用下划线分词并保持 SQL 表名大小写与配置一致。
- 支持使用方追加自定义拦截器，执行顺序须保留分页和命名约束。

[模块目录](../framework-starter-persistence-mybatisplus/) · 基础契约 [`framework-persistence`](../../framework/docs/SCOPE.md#framework-persistence)

### `framework-starter-scheduler-xxljob`

- 提供 XXL-JOB executor 适配，`scheduler.xxljob.enabled` 控制开关，开启时要求 `admin-addresses`；executor 的应用标识遵循 namespace 解析约定。
- 定时任务只承载兜底、补偿和批处理等异步辅助能力，不作为核心实时链路的前置依赖。

[模块目录](../framework-starter-scheduler-xxljob/)

### `framework-starter-webmvc`

- 提供 Spring MVC 的 CORS（`framework.webmvc.cors`）和统一异常处理自动配置。
- 支持标准请求体和无请求体的框架具体上下文请求参数，统一覆盖受保护 Header。AppRequest 的 appId/appPlatform/appVersion 来自 APP_ID/APP_PLATFORM/APP_VERSION，ClientContext.clientId 只来自 CLIENT_ID（X-Client-Id），AuthenticatedSessionContext 来自 USER_ID/SESSION_ID；不读取 X-Channel-Code。缺失 Header 也覆盖为 null。starter 只完成绑定；参数上的 `@Valid`/`@Validated` 负责校验必填契约。
- MVC 统一返回无数据的标准错误响应。请求校验、请求体格式和其他协议拒绝使用对应 Web 入站错误；返回值约束异常与未分类异常返回 `INTERNAL_ERROR/500`。业务异常 `BizException` 保留既有 200 与稳定错误码；`TechException`（含 `FrameworkException`）返回 500 和技术错误标准消息，不透出调用点诊断文本。
- MVC 的 ErrorResponseException 和实现 ErrorResponse 的标准 Servlet 协议异常保留原 HTTP 状态及响应 Header（如 405 的 Allow、415 的 Accept）；Controller 异常翻译不接管 Servlet Filter/Security 链。

[模块目录](../framework-starter-webmvc/) · 基础契约 [`framework-core`](../../framework/docs/SCOPE.md#framework-core)

### `framework-starter-webflux`

- 提供 reactive 应用的 Controller 请求上下文绑定与 REST 异常翻译自动配置，不依赖 webmvc、gateway 或 Servlet。
- 标准请求体及 reactive 请求体元素均先绑定受保护 Header，再执行入口声明的校验；保留原媒体类型、解码行为和标准请求体使用方式。
- 支持无请求体的四个框架具体上下文请求类型，Header 字段与覆盖语义与 WebMVC 相同；版本声明由入口清洗，starter 不重复 gateway 规则。
- 只在 reactive Web 应用生效，允许替换默认适配能力，并沿用应用已有的消息读取和校验配置；运行时技术由最终服务选择。
- WebFlux 的统一错误响应遵循与 MVC 相同的状态映射；仅处理 Controller 边界：外部输入失败使用 Web 入站错误，返回值约束失败使用 `INTERNAL_ERROR/500`；业务异常 `BizException` 保留错误码及既有 200 响应约定，`TechException`（含 `FrameworkException`）和未分类异常返回 500，ErrorResponseException（包括 ResponseStatusException）保留 HTTP 状态及响应 Header。不接管 WebFilter/Security 拒绝或代理响应。
- 本模块不提供 CORS 自动配置；服务按部署策略配置，不覆盖 Spring Security 或 SCG 的 CORS 行为。

[模块目录](../framework-starter-webflux/) · 基础契约 [`framework-core`](../../framework/docs/SCOPE.md#framework-core)

## 默认日志边界

- MVC 和 WebFlux 的技术异常与未知异常分别以 WARN 和 ERROR 记录错误码与异常类型。异常消息和原因链可能含请求数据，默认不传递原始 Throwable。服务需要堆栈时，应在受控环境验证脱敏和访问限制。
- RabbitMQ 成功确认不逐条输出。否定确认与退回按回调实例分别限频，首次及间隔一分钟后的下一次输出窗口计数。退回保留触发输出的 replyCode，省略关联标识、原因原文、交换机与路由键。
- Noop 事件存储和发布器首次收到有效事件时记录 INFO，此后每个实例至少间隔一分钟，由下一次调用输出累计忽略数量和窗口时长。没有定时刷新，尾部计数可能未输出，不能用作精确统计或审计。
- 可靠 Outbox 的补偿摘要与同类故障各自按一分钟窗口汇总。队列定时采样默认关闭，启用时复用应用提供的调度器。应用负责监听器异常分类和重试策略。消息指标、追踪和调度职责见[消息与补偿监控](TECH.md#消息与补偿监控)。
- 以上仅限定 starter 自身输出。使用方负责 MDC、第三方日志、采集器及存储访问控制。

## 集成测试工程

- `framework-starter-tests` 按能力或完整场景建立独立测试子模块，例如 `framework-starter-outbox-rabbitmq-test`。
- 场景覆盖与手工观测入口见各测试子模块的同名文档；测试组织见[集成测试组织](TECH.md#集成测试组织)。
- `framework-starter-tests` 不随每次常规 `verify` 重复执行；仅在测试子模块的直接或传递依赖发生变更时执行受影响场景。

[模块目录](../framework-starter-tests/)
