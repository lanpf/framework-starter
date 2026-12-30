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
| [方法审计](#framework-starter-audit)与 [Actuator 写入](#framework-starter-audit-actuator) | 提供可信操作者与受控仓库，审核字段选择，通过 Spring 代理调用同步方法 |

其余适配能力见[模块清单](../README.md#模块地图)。版本及迁移见[技术基线](TECH.md)。

## 使用方依赖

在使用方的 `dependencyManagement` 中导入同版本的 `com.cloud:framework-dependencies` 和 `com.cloud:framework-starter-dependencies`，再按需声明无版本号的 `com.cloud:framework-starter-*`。前者管理基础契约和技术栈版本，后者仅管理下列 14 个生产 starter。测试模块不发布。正式发布前检查项目版本、导入的 BOM 和解析后的依赖树，禁止使用 SNAPSHOT。

各 starter 传递所需的 framework 契约。第三方 API 由使用方在编译和运行时提供，具体坐标见各模块 POM 的 `provided` 声明。使用方可通过已选的 Spring Boot 技术栈提供这些库，直接使用其 API 时应直接声明对应依赖。所有模块均使用 `spring-boot-autoconfigure` 和 Spring Context。Lombok、`mapstruct-processor`、`lombok-mapstruct-binding` 只用于构建 starter，无需在消费端运行时引入。

| 模块后缀 | 使用方提供的技术能力及条件 |
| --- | --- |
| audit | 默认快照需要 Jackson Databind 和应用的 `ObjectMapper`。除公共依赖外提供 `spring-aop`、`spring-expression`、`slf4j-api` 和 `micrometer-core`。HTTP 动作解析另需 `spring-web`。启用时需[时钟](#framework-starter-autoconfigure)、可信主体解析器和写入器。 |
| audit-actuator | `spring-boot-actuator` 和 Jackson Databind，默认写入器需要 `ObjectMapper` 和 `AuditEventRepository`。方法审计还须显式引入 [audit](#framework-starter-audit) 并满足其依赖。 |
| autoconfigure | Jackson Databind、`jackson-annotations`、`jackson-datatype-jsr310`、`spring-web` 和 `spring-data-commons` 提供日期转换及 Jackson 定制。 |
| domain-eventstore | SLF4J。默认存储还需 `mapstruct`、Jackson Databind，以及使用方提供的发号器和仓库。 |
| id-cosid | `cosid-core` 及使用方配置的 `IdGeneratorProvider`。 |
| lock-redis | Jakarta Validation、Hibernate Validator。默认使用 `spring-integration-redis` 和 `spring-data-redis`，选择 Redisson 时提供 `redisson` 和 `redisson-spring-boot-starter`。 |
| message | `spring-messaging`、Jackson Databind 和 SLF4J。可选 FastJSON 转换器由使用方提供。 |
| message-rabbitmq | `spring-rabbit`、`spring-amqp`、Spring Messaging、Spring TX、Jackson Databind、Jakarta Validation、Hibernate Validator 和 SLF4J。分区发送需启用 Spring 方法校验。仅应用侧 consistent-hash 选择器需要 Guava。可选发布指标和消息观测需 `micrometer-core` 和 `micrometer-observation`，不要求应用提供时钟或调度器。 |
| outbox | Spring AOP、Jakarta Validation API、校验实现、Spring 方法校验和 SLF4J。可靠模式另需[时钟](#framework-starter-autoconfigure)、Spring TX、Spring Retry、Jackson Core、配置 Java Time 模块的 `ObjectMapper`、`IntegrationEventOutboxRepository` 和支持发布确认的 `PartitionedOperations`。可选指标需 `micrometer-core`。 |
| persistence-jpa | Hibernate ORM 的 `hibernate-core`。 |
| persistence-mybatisplus | `mybatis-plus-annotation`、`mybatis-plus-extension` 和 `mybatis-plus-jsqlparser`。 |
| scheduler-xxljob | `xxl-job-core` 和 Jakarta Validation。启用时提供 namespace 解析及管理端配置。 |
| webmvc | `spring-webmvc`、Servlet 容器及其 Jakarta Servlet API、Jakarta Validation 和 SLF4J。 |
| webflux | `spring-webflux`、`reactor-core`、Jakarta Validation 和 SLF4J。 |

配置绑定或请求校验需要可用的 Bean Validation 实现。Outbox 的两种模式都需要配置绑定校验和方法校验。Boot 应用可引入 `spring-boot-starter-validation` 并保留校验自动配置。最小类路径可使用 `hibernate-validator` 和默认消息插值所需的 Jakarta EL 实现（如 `tomcat-embed-el`）。版本管理不会自动引入运行时实现，也不会提供连接、事务或业务配置。

## 模块能力

### `framework-starter-bom`

- 管理工程内除自身外的全部 starter module 版本约束，不承载运行时代码。

[模块目录](../framework-starter-bom/)

### `framework-starter-dependencies`

- 聚合导入 `framework-starter-bom`，作为服务工程统一引入的版本管理入口。

[模块目录](../framework-starter-dependencies/)

### `framework-starter-autoconfigure`

- 提供可替换的 `java.time.Clock`。应用未提供时，[ClockAutoConfiguration](../framework-starter-autoconfigure/src/main/java/com/cloud/framework/starter/autoconfigure/clock/ClockAutoConfiguration.java) 使用 `Clock.systemDefaultZone()`。应用可自行提供唯一可注入的 Clock，测试可使用 `Clock.fixed(...)`。需要时钟的 starter 直接注入 Clock，由使用方引入本模块或提供自己的 Bean。
- 类路径存在 Spring Data 的 `Jsr310Converters` 时，自动向 Spring 管理的 `ConverterRegistry` 注册 JSR-310 转换器。
- 提供日期时间格式转换和 namespace 解析。普通 `java.util.Date` 使用 `spring.jackson.date-format` 指定的格式输出并优先按该格式读取，时区由 `spring.jackson.time-zone` 控制。未配置格式或指定 `DateFormat` 实现类时沿用 Spring Boot 行为。
- `LocalDate`、`LocalDateTime`、`LocalTime` 的自定义读写格式分别使用 `spring.jackson.module.java-time.local-date-pattern`、`local-date-time-pattern`、`local-time-pattern`。这些类型不附加时区。智能日期时间输入中的 `.1`、`.12`、`.123` 分别表示 100、120、123 毫秒。详见[Jackson 日期时间兼容规则](TECH.md#jackson-日期时间兼容规则)。
- 解析 namespace 时须传入非空的 [Namespaced 载体](../../framework/docs/SCOPE.md#framework-core)。载体缺失时抛出错误码为 `100001` 的框架异常。载体的 namespace 值为空或空白时使用 `spring.application.name`，仍不可用时使用 `application`。
- 提供统一资源 Key 解析能力，使用方传入业务键段，由命名解析能力确定最终资源名。

[模块目录](../framework-starter-autoconfigure/) · 基础契约 [`framework-core`](../../framework/docs/SCOPE.md#framework-core)

### `framework-starter-audit`

默认关闭。核心通过 `AuditAutoConfiguration` 统一处理启用和关闭，显式排除该入口也会跳过关闭时的强制声明检查。核心和 Actuator 适配器均只接受未配置或 `true`、`false`（忽略大小写）。空字符串、数字及拼写错误会使启动失败。同步方法审计核心实现不依赖 Actuator。启用时需要 Micrometer API，`MeterRegistry` Bean 可选。[技术设计](TECH.md#actuator-方法审计)

- `framework.audit.enabled=true` 装配同步方法审计。启动时将可发现的 `@Audit` 编译成按实际类型和方法缓存的 `AuditDefinition`。HTTP 方法可从具名映射补齐 `action`，返回类型 Profile 提供缺省的返回失败判定及载荷字段。
- 方法执行前解析可信操作者和可选的关联标识，将选取的入参字段一次序列化为 JSON 对象文本，所有终态共用这份快照。方法正常返回时按 `returnFailureWhen` 选择 `onReturnSuccess` 或 `onReturnFailure`。抛异常时直接使用默认异常规则，从归一化后的 `BaseException` 取出错误字段。
- 启用时扫描发现非法声明或缺少必需 Bean 将导致启动失败。关闭或未配置审计时，核心 starter 检查可发现的 Spring Bean，仅因发现强制声明而拒绝启动。无法预测实际类型时，普通声明不触发关闭保护。
- `@Audit` 默认使用 `AuditPolicy.BEST_EFFORT`。主体、资源、动作、关联标识或入参快照提取失败时跳过本次审计，方法仍执行一次。终态构造或同步写入失败时保留原返回值或业务异常。应用须隔离写入故障，避免审计失败使业务事务回滚。主体解析器只读取可信身份，认证和授权必须独立执行。
- `@Audit(policy = AuditPolicy.REQUIRED)` 在准备失败时阻断执行。方法正常返回但终态构造或写入失败时抛出含原始原因的 `FrameworkException`。强制审计故障统一使用 `AuditError.REQUIRED_AUDIT_FAILED`（`100540`）。方法已抛异常时保留原异常，在支持抑制时附加审计失败。业务与审计抛出同一异常实例时，附加异常保留错误码和阶段，省略指向原异常的原因引用。应用若允许特定异常触发提交，须验证双重失败路径，无法可靠识别时禁止单独提交业务变更。两种策略都只处理普通审计异常，审计组件抛出的 `Error` 继续传播。
- 两种策略共用 `AuditRecorder<AuditRecord>`。写入器通过 `record.policy()` 获取本次声明的策略。自定义记录实现必须提供非空的 `getPolicy()`。框架传递策略并处理故障传播。强制审计须由应用在调用前确认业务变更与审计记录能够原子生效，无法保障时拒绝操作。Actuator 仓库或注解本身不能证明原子性，参见[应用原子性验证](../framework-starter-tests/framework-starter-audit-actuator-test/docs/AuditAtomicityIT.md)。
- 审计开关取值或声明配置非法时使用 `100004`。快照序列化、Actuator 反序列化分别使用 `100005`、`100006`。受拦截的方法按审计策略处理这些故障，强制审计对外仍使用 `100540`。
- `AuditRecord.input()` 与 `output()` 是独立的 JSON 对象字符串，空字段集为 `{}`，显式声明的 null 字段保留。方法内修改入参及调用方修改返回对象均不改变已生成的快照。`correlationId()` 缺省为 null。可提供 `AuditSnapshotter` 替换默认实现，须遵守相同的快照契约。核心在提取时检查非空白及对象外层边界，完整 JSON 语法由实现方保证。
- `AuditFailureHandler` 仅负责诊断。默认实现按策略及阶段逐次统计故障，聚合后才向 `auditFailureTaskExecutor` 提交异步日志摘要。限频不减少实际审计写入。默认诊断线程池仅通过名称限定注入，不参与普通业务执行器的默认选择。应用可提供同名 Executor，建议同时设置 `@Bean(defaultCandidate = false)` 以保持隔离。提供自定义处理器时不会创建默认诊断线程池。框架调用处理器的 `handle`，处理器抛出的运行时异常进入独立限频诊断。定时器正常运行时即使没有后续请求也会汇总，关闭时输出剩余计数，不改变方法执行或失败传播策略。详见[故障处理与限频](TECH.md#审计故障处理与限频)。
- 每个[故障聚合窗口](TECH.md#审计故障窗口的并发与容量)最多保留 32 个常规分类。超限后按策略和阶段分别合并到 `other`，溢出分类不占常规名额。常规名额释放后，下一次新分类登记可以使用该名额，已合并的次数留在原 `other` 桶。首条立即生成摘要，此后按 60 秒间隔汇总。提交被拒时归还计数，不逐次重投。单个摘要超过 `Long.MAX_VALUE` 时饱和。限频只作用于诊断输出。
- 默认处理器最多跟踪 1024 个未领取摘要，满额时归还计数。关闭时逐条尝试同步输出未领取摘要和窗口余数，已领取的输出可在关闭返回后完成。日志后端抛出运行时异常时继续处理其余摘要，失败的输出不重投。重复关闭或执行旧任务不会重复清算。详见[诊断任务归属与定时器生命周期](TECH.md#诊断任务归属与定时器生命周期)。

[接入示例与验证](../framework-starter-tests/framework-starter-audit-actuator-test/docs/MethodAuditIT.md) · [消费方迁移](TECH.md#消费方迁移)

应用须提供唯一可注入的 `AuditPrincipalResolver`，实现 `AuditResolver` 的 `resolve(method, targetType, arguments)` 返回非空白的稳定标识；通常从认证上下文或网关写入的请求头取值，仅在确认来源可信时才使用入参回退。写入器需提供 `AuditRecorder<AuditRecord>`，或引入 `framework-starter-audit-actuator` 使用 Actuator 默认写入器。缺少必需 Bean 时启动失败。

使用 `-parameters` 编译含具名参数的声明。通过 Spring 代理调用公开同步方法。懒加载或工厂创建的对象在启动期只能预测接口时，首次拦截按具体实现补编译并缓存成功的定义。同一注册版本中，加入同一目标类型和具体方法本轮编译的调用共享成功定义或原始编译故障。等待者不会自行重试。失败不缓存，本轮结束后的新调用可以重新编译。各次调用独立执行审计策略和故障报告。不同方法可并行编译，自定义 `AuditActionResolver` 和 `AuditReturnFailureProfile` 应支持并发调用，避免在编译期间回调待编译的审计方法。详见[延迟编译与并发注册](TECH.md#延迟编译与并发注册)。扫描完成前已进入拦截器的调用或补编译失败按准备故障处理。已知尽力策略时仅执行业务一次，强制策略或无法判断策略时以 `100540` 阻止执行。自调用、手工创建的对象和直接注册的原始单例不受代理保护。不要使用 final 类或方法、异步及响应式入口。

只选取必要的安全字段。Starter 不做脱敏，也不内置遮蔽规则；字段值、主体、动作、资源、关联标识和公开错误消息均按原样写入，必须由声明方保证适合审计留存。禁止把完整请求、响应或敏感明文作为字段传入。生产环境需接入有确认能力的受控仓库及指标报警，内存仓库只用于测试。

[模块目录](../framework-starter-audit/) · 基础契约 [`framework-audit`](../../framework/docs/SCOPE.md#framework-audit)

### `framework-starter-audit-actuator`

本模块独立提供基于 Actuator 的默认写入器。独立接入同样遵守[审计开关约定](#framework-starter-audit)。仅引入本模块不会启用方法拦截。第三方 `provided` 依赖由应用提供，按[使用方依赖](#使用方依赖)选择对应行。

| 接入方式 | 应用选择的 starter | 开启审计后应用提供的 Bean |
| --- | --- | --- |
| 自定义方法审计写入 | `audit` | `ObjectMapper`、`Clock`、`AuditPrincipalResolver`、`AuditRecorder<AuditRecord>` |
| 仅向 Actuator 写入已有记录 | `audit-actuator` | `ObjectMapper`、`AuditEventRepository` |
| 方法审计写入 Actuator | `audit` 和 `audit-actuator`，同时满足两行依赖 | `ObjectMapper`、`Clock`、`AuditPrincipalResolver`、`AuditEventRepository` |

表中列出默认快照和默认 Actuator 写入器所需的 Bean。Clock 可以由[通用自动配置](#framework-starter-autoconfigure)提供。

- 启用 `framework.audit.enabled=true` 且应用未提供 `AuditRecorder<AuditRecord>` 时，装配 `ActuatorAuditRecorder`：沿用记录的操作者和时间，以 `resourceType.action.outcome` 生成 `AuditEvent.type`，将 `input`、`output` 还原为结构化映射，与非空白的 `correlationId` 一同组成 `AuditEvent.data`。外部提供的 `AuditRecord` 必须有策略、时间和结果，主体、资源类型及动作不得为空白。缺少必要元数据时以 `100001` 拒绝。关联标识可空，空白时忽略。两份快照须为 JSON 对象文本，非法时以 `100006` 拒绝，不写入部分记录。
- 写入通过 `AuditEventRepository` 确认，需要应用提供该仓库。升级已开启扫描的应用时，须同步提供主体解析器和写入通道。
- 应用提供可注入的通用 `AuditRecorder<AuditRecord>` 时默认写入器退让。只提供 `AuditRecorder<SecurityRecord>` 等专用子类型写入器时，Actuator 仍为通用方法审计提供写入器。声明 Bean 时请保留完整泛型，并确保通用写入器可唯一解析。

[模块目录](../framework-starter-audit-actuator/) · 核心实现 [`framework-starter-audit`](#framework-starter-audit)

### `framework-starter-id-cosid`

- 直接调用 `nextId` 时，null 或空白的发号器名称触发 `100001`。有效名称对应的发号器未注册时，保留 CosId 的查找异常，不切换到共享发号器。
- 提供 CosId 发号适配；使用方须提供发号配置及 provider，缺失 generator name 时快速失败。JDBC、Zookeeper 等运行时能力由引用方显式选择，starter 不强绑定具体存储。

[模块目录](../framework-starter-id-cosid/) · 基础契约 [`framework-id`](../../framework/docs/SCOPE.md#framework-id)

### `framework-starter-lock-redis`

- Redis 分布式锁装配，`framework.lock.redis.provider` 选择 `spring-integration`（默认）或 `redisson`。
- 使用方提供等待时间和业务锁键段；两种 provider 均规范化键段并只注入一次 namespace。namespace 优先 `framework.lock.redis.namespace`，回退 `spring.application.name`、`application`。
- `lease-time` 统一表示首次或固定 TTL，至少为 1 秒且须能用 `long` 纳秒表示；开启 `auto-renewal` 时两种 provider 均支持续期，关闭时均使用固定 TTL 到期释放。
- 两种 `LockProvider` 在资源名归一化前拒绝缺失、空数组及含 null 或空白段的键（`100001`）。解析结果为空白或底层未返回锁时报告 `100002`。
- Redisson watchdog 超时须与 `lease-time` 一致。看门狗配置冲突或直接构造 Redisson 锁时租期换算溢出，均使用 `FrameworkError.CONFIGURATION_INVALID`（`100004`），显式诊断注明相关配置项，对外消息为 `FRAMEWORK: Invalid configuration`；两种 provider 锁数据结构不同，运行期不得混用。
- `LockExecutor` 只管理锁内执行边界：锁保护数据库工作时，由调用方先获取锁、再开启事务，事务提交或回滚完成后才释放锁；方法返回不代表事务完成，存在外层事务或代理时需自行验证真实的事务边界。

[模块目录](../framework-starter-lock-redis/) · 基础契约 [`framework-lock`](../../framework/docs/SCOPE.md#framework-lock)

### `framework-starter-domain-eventstore`

- 提供技术中立的 `DomainEventEnvelope`、持久化 repository/mapper 契约和默认编排。
- `domain-event.store.mode` 选择 `default`（默认，`DefaultDomainEventStore` 持久化）或 `noop`（只记录日志）。
- default 模式在写入时通过 `domain_event` ID 空间分配全局唯一、趋势递增的持久化记录标识；事件发生时间保留绝对时间语义。
- `appendAll` 允许 null 和空批次。批内存在 null 事件时，在取号前按 `100001` 拒绝。发号或映射结果违约使用 `100002`，事件写入 JSON 失败使用 `100005`。详见[技术接口校验与错误分类](TECH.md#技术接口校验与错误分类)。
- 具体数据库 repository 实现由服务或独立技术适配 module 提供。
- noop 模式面向开发联调与无存储降级场景，按实例限频记录忽略数量；生产高频场景应选择 default 实现或自行替换 Store。

[模块目录](../framework-starter-domain-eventstore/) · 基础契约 [`framework-domain`](../../framework/docs/SCOPE.md#framework-domain)、[`framework-ratelimiter`](../../framework/docs/SCOPE.md#间隔计数器)

### `framework-starter-message`

- 提供 ByteArray、String、Jackson 与可选 FastJSON 消息转换能力，沿用使用方的 Jackson 配置。
- 可选 FastJSON 注册失败仅记录 WARN，不阻断启动。

[模块目录](../framework-starter-message/) · 基础契约 [`framework-message`](../../framework/docs/SCOPE.md#framework-message)

### `framework-starter-message-rabbitmq`

- 提供 RabbitMQ 消息发送、消费、分区与延迟能力，沿用使用方的连接和基础设施配置。
- 生产者可靠性 `framework.rabbitmq.producer.reliability-mode` 选择 `transaction` 或 `publisher-confirm`，未配置时保持 Spring Rabbit 原生行为；publisher-confirm 支持单条与批量等待确认，`confirm-timeout` 控制每次等待上限，截取的整毫秒数须能用 `long` 表示。单条和批量等待的确认被取消时均使用 `100402`。
- `framework.rabbitmq.producer.confirm-timeout`（默认 5 秒）与 `framework.rabbitmq.delayed.tick-duration`（默认 1 秒）均至少为 1 毫秒。启动时还会检查 `tick-duration` 是否为整数毫秒，例如 `PT0.0015S` 会被拒绝。请求延迟仍可包含小数毫秒，正延迟向上取整到完整 tick。
- RabbitMQ 内置分区模板按需创建。仅消费分区消息无需配置发送确认。使用分区发送时须设置 `framework.rabbitmq.producer.reliability-mode=publisher-confirm`。未配置确认模式、使用事务通道或缺少关联确认及退回支持时，模板创建失败。单条与批量均须等待确认，无法路由时即使收到 ACK 也按失败处理。确认模式和超时在创建确认组件时确定。消费者应配置 JSON 消息转换器并声明具体的监听参数类型。
- 消费者可靠性仅在显式选择 `transaction` 时增强，未配置保持原生行为。
- 分区消息通过 `routing-mode` 区分应用侧 `selector`（`hash` 默认 / `consistent-hash`，后者需要 Guava，缺失即启动失败）与 RabbitMQ `consistent-hash-plugin` 路由。
- 普通与分区监听器优先使用名为 `defaultMessageConverter` 的 Spring Messaging 转换器。独立引入 RabbitMQ starter 时，缺少该 Bean 会使用 `GenericMessageConverter` 做基础类型转换。需要复合转换时可引入 [消息 starter](#framework-starter-message) 或提供同名 Bean。此规则不改变 AMQP 消息体的编解码。
- 同一应用上下文内，`@PartitionedRabbitListener` 对同一目的地只注册第一个发现的监听器，重复声明会记录警告。启动期间或之后才初始化的监听器也按既有拓扑逐分区注册，详见[分区监听器注册](TECH.md#分区监听器注册)。
- 拓扑声明和容器注册失败都会向调用方传播，不在后台自动重试。启动注册重试保留成功分区的进度。延迟创建监听器失败时，框架尝试撤销本轮为该 Bean 登记的端点，允许后续重新创建。已发生的消息处理不会回滚，消费方仍需保证幂等。
- 分区消费每个 queue 使用 Single Active Consumer；单 queue 消费者并发固定为 1，prefetch 由 `framework.rabbitmq.partitioned.listener.prefetch` 配置；支持 `simple` 与 `direct` container，dead-letter 开启时被拒消息不重回队列。
- 延迟消息使用二进制分层 TTL + DLX，不依赖延迟插件，也不与分区消息组合；`tick-duration` 为最小延迟精度，`levels` 决定最大 tick 数；默认 quorum queue + at-least-once dead lettering，业务消费者保持幂等。
- 分区与延迟拓扑在启动完成初始化时声明。零延迟和正延迟分别使用独立的投递交换机，允许同时使用 `orders` 和 `1.1.1.orders` 等目的地。复用已有 Broker 时请先检查[投递绑定](TECH.md#rabbitmq-投递与批量发送)。
- `RabbitTopologyDeclarer` 是普通技术接口。拓扑初始化前整批检查目的地，内置分区和延迟声明器直接调用时也拒绝空值、空白及含 `*` 或 `#` 的目的地，错误码为 `100004`。
- 通过容器注入分区和延迟模板。内置及替换模板须启用默认组方法校验。创建模板时检查代理，分区模板按需检查。直接构造会绕过代理。空白目的地、null 消息或来源、空批次、null 元素和缺失的提取函数在进入方法前被拒绝，保留属性路径与批量索引。普通正文不级联校验业务字段。
- 提取函数返回非法正文、分区键或延迟时使用 `100001`。自定义选择器必须返回从零开始且小于分区数的索引。确认和路由失败使用[四项消息错误码](TECH.md#rabbitmq-错误分类)，错误响应不得包含内部诊断。
- 分区模板遵循 [PartitionedOperations 契约](../../framework/docs/TECH.md#分区发送)。单条和批量发送均可从同一来源分别提取正文、消息头、分区参数。省略 `payloadSupplier` 时使用来源本身作为正文。普通对象与字符串使用配置的消息转换器，`byte[]` 原样传输，默认内容类型为 `application/octet-stream`，不设置编码。二进制正文可通过消息头 `content-type` 和 `content-encoding` 分别声明 AMQP 内容类型与编码，详见[属性映射](TECH.md#rabbitmq-投递与批量发送)。
- 分区模板在首次发送前完成整批提取、路由和消息转换，准备失败时零发送。延迟模板预先准备路由与消息头，发送时逐条转换。两者在开始投递后都可能部分成功，重试需考虑重复投递。

[模块目录](../framework-starter-message-rabbitmq/) · 基础契约 [`framework-message`](../../framework/docs/SCOPE.md#framework-message)、[`framework-ratelimiter`](../../framework/docs/SCOPE.md#间隔计数器)

### `framework-starter-outbox`

- 提供技术中立的 `IntegrationEventOutboxEnvelope`、持久化仓库契约和 `direct`、`reliable` 两种模式。两种模式都无需 MapStruct 和 `framework-core`。应用自行选择数据库映射方式。
- `framework.outbox.integration-event.mode`：`direct` 为默认，直接调用发布器，不存储状态。`reliable` 先持久化再异步发布。非法模式会导致启动失败。详见[模式装配](TECH.md#outbox-模式装配)。
- reliable 模式：调用方须将业务写入与 Outbox 追加放在同一个开启同步的 Spring 本地读写事务中。无实际事务、只读或同步未开启时，在序列化和入库前拒绝。仅在提交后发送 signal，回滚不发送。提交后 signal 派发失败会记录告警，已提交的记录由补偿扫描接管。即时重试支持 retry/no-retry 异常类型及 fixed、uniform-random、exponential、exponential-random 退避，fallback 扫描兜底；signal、即时重试和 fallback 均以 `batchId` 为单位。
- 可靠模式的 `integrationEventOutboxTaskExecutor` 专用于提交后的异步发布，不参与普通执行器的默认选择。应用可提供同名 `AsyncTaskExecutor` 覆盖，建议也设置 `@Bean(defaultCandidate = false)`。
- 同批事件的聚合类型必须一致，聚合 ID 可不同。入口参数违反约束时返回校验违规。事件序列化失败使用 `100005`，信封或整批快照无效使用 `100500`，确认后失去认领权使用 `100002`。详见[Outbox 错误分类](TECH.md#outbox-错误分类)。
- 通过构造器注入 `IntegrationEventOutbox`，直接模式的发布器通过 `IntegrationEventPublisher` 注入。两种模式的默认发布器选用 `PartitionedOperations` 时，单发和批发的全部重载都须经过方法校验，包括非 RabbitMQ 实现。自定义直接发布器不会触发未使用的懒加载发送端口。应用不得自行创建受管实现或绕过代理。替换这些端口时，在实现类上声明 `@Validated`，保留默认组和接口上的级联约束。缺少必要校验基础设施或选用的端口缺少有效方法校验代理时启动失败。详见[方法校验保护](TECH.md#outbox-方法校验保护)。
- 代理在方法执行前校验参数及事件的扩展约束。默认配置下违规抛出 `ConstraintViolationException`。事件入参统一使用 Bean Validation，直接构造实现类会绕过方法校验。批次不能为空，事件必须满足[集成事件契约](../../framework/docs/SCOPE.md#framework-message)，`appendAll` 和 `publishAll` 通过 `@SingleAggregateType` 要求同批聚合类型一致，允许不同聚合 ID、事件类型和载荷类型。任一事件无效时整批拒绝，不发送、不落库、不触发 signal。
- 可靠模式由应用实现 [IntegrationEventOutboxRepository](../framework-starter-outbox/src/main/java/com/cloud/framework/starter/outbox/persistence/IntegrationEventOutboxRepository.java)。仓库须原样返回 `prepareClaim` 收到的批次 ID 和本轮令牌，不匹配时以 `100002` 拒绝认领。仓库只查询元数据准备认领，分页前排除状态、重试次数或令牌不一致的批次。详见[仓库契约](TECH.md#可靠-outbox-仓库契约)。
- reliable 模式入库时记录 `batchId` 和 `batchSequence` 保持批内顺序，数据库状态整批从 `PENDING` 推进到 `PUBLISHING`、`PUBLISHED`。
- direct 模式使用 `IntegrationEventPublisher` 发布业务事件。有 `PartitionedOperations` 时按聚合类型和聚合 ID 分区，否则默认使用仅记录日志的联调发布器。
- reliable 模式要求支持单条确认的 [PartitionedOperations](../../framework/framework-message/src/main/java/com/cloud/framework/message/PartitionedOperations.java)、仓库、应用时钟和支持 Java Time 的 `ObjectMapper`。所有分区实现必须原样发送字节，仅在中间件确认成功后返回，失败或结果未知时抛出异常。缺少必要 Bean 时默认可靠发布器启动失败。direct 模式仅在没有自定义发布器且没有分区端口时使用 Noop。存在分区模板定义时，默认 direct 和 reliable 发布器均在启动时解析发送端口，确认配置错误将导致启动失败。
- 通用 `IntegrationEventPublisher.publishAll` 使用共同的聚合类型作为目的地，逐条使用聚合 ID 作为分区键。方法校验通过后，分区发布器一次提交整个列表，每条正文保留完整事件。RabbitMQ 需要 `publisher-confirm`，在同一通道按输入顺序发送后等待整批确认。任一确认失败都会导致批量调用失败，已发事件不会撤回，重试需考虑重复投递。不同队列之间不保证消费顺序。
- 应用可使用 `DefaultIntegrationEvent<T>` 或自定义 `IntegrationEvent<T>`，实现六个 record 风格访问器，沿用默认 JavaBean getter。业务载荷 `payload` 必填并级联校验。通过 `eventType()` 显式声明稳定的业务类型，例如 `order.created`。可靠模式追加时只序列化一次，保存 JSON 原文。首次发布、重试和补偿均在[整批校验](TECH.md#事件身份校验)通过后按原文发送。发生时间精度损失也会导致拒发。部分成功后重试可能重复发送已确认的事件。
- reliable 的发布、认领和补偿在业务事务之外执行。每次认领都生成唯一令牌，过期回收后旧令牌无法更新新持有者的状态。只有存储状态受令牌保护，已交给消息系统的请求仍可能重复送达。
- 使用方在事务外定期调用 `IntegrationEventOutboxFallbackPublisher.publish(batchSize, maxRetryCount)`，两个参数均须为正数。每次先回收过期认领，再扫描待发布批次。每个阶段最多处理 `min(batchSize, recovery.max-batch-size)` 个批次。所有实例应使用一致的重试上限。补偿失败或租约过期各消耗一次次数，达到上限后进入 `FAILED`，由使用方告警、核对和处置。
- `framework.outbox.integration-event.recovery` 下的 `publishing-timeout` 默认 300000 毫秒，`max-batch-size` 默认 100，`max-run-millis` 默认 60000 毫秒。扫描预算从首次查询前开始计算，跨批次共享。每次发送前同时核对剩余租约和补偿预算，不能中断在途数据库操作或消息确认。请另设数据库和消息确认超时。
- 同一前缀下 `max-events-per-batch` 默认 100，限制 reliable 单批事件数量。等于上限时允许追加，超过上限时在映射、写入和注册提交后信号前以 `100001` 整批拒绝。存量超限批次标为 `FAILED/BATCH_TOO_LARGE`，不拆分。下调重试上限后，补偿扫描将已达到新上限的待发布批次转为 `FAILED/RETRY_LIMIT_REACHED`。两种情况均保留原重试次数。
- `send-reserve-millis` 默认 5000 毫秒，须非负且严格小于租约和扫描预算。建议覆盖单次确认超时、网络开销与状态提交余量。[仓库契约与恢复语义](TECH.md#可靠-outbox-仓库契约)
- 事件发生时间和 outbox 的创建、发布、失败等状态时间均使用绝对时间；状态时间使用应用提供的[时钟](#framework-starter-autoconfigure)。
- 具体数据库 repository 实现由服务或独立技术适配 module 提供，starter 不绑定 JPA、MyBatis 等持久化技术。
- 消费侧约定：消费者完成消费的去重记录必须与本地业务写入在同一事务内原子提交；非事务的外部副作用需配套可恢复的幂等协议。starter 侧重放（signal 丢失、PUBLISHING 超时回收）按 at-least-once 投递，安全性依赖上述幂等约定。

[模块目录](../framework-starter-outbox/) · 基础契约 [`framework-message`](../../framework/docs/SCOPE.md#framework-message)、[`framework-ratelimiter`](../../framework/docs/SCOPE.md#间隔计数器)

### `framework-starter-persistence-jpa`

- 为 JPA 表名应用 `framework.persistence.naming` 的前缀和后缀。实体名按约定使用 `OrderItemDO` 这样的形式。默认后缀 `_d_o` 归一化为 `do`，按物理表名末尾字面匹配，`todo` 也会被裁为 `to`。请避开命名冲突或禁用后缀裁剪，详见[表名约定](TECH.md#持久化表名约定)。

[模块目录](../framework-starter-persistence-jpa/) · 基础契约 [`framework-persistence`](../../framework/docs/SCOPE.md#framework-persistence)

### `framework-starter-persistence-mybatisplus`

- 分页按 `framework.persistence.database` 显式指定数据库类型，不支持的类型启动即失败；对 SQL 中的表名按字面去后缀并补前缀。与 JPA 共用配置时，按[表名约定](TECH.md#持久化表名约定)分别核对两种入口的结果。
- 支持使用方追加自定义拦截器，执行顺序须保留分页和命名约束。

[模块目录](../framework-starter-persistence-mybatisplus/) · 基础契约 [`framework-persistence`](../../framework/docs/SCOPE.md#framework-persistence)

### `framework-starter-scheduler-xxljob`

- 提供 XXL-JOB executor 适配，`scheduler.xxljob.enabled` 控制开关，开启时要求 `admin-addresses`。`scheduler.xxljob.port` 默认 9999，允许 1 至 65535（含边界）。执行器的应用标识遵循 namespace 解析约定。
- 定时任务只承载兜底、补偿和批处理等异步辅助能力，不作为核心实时链路的前置依赖。

[模块目录](../framework-starter-scheduler-xxljob/)

### `framework-starter-webmvc`

- 提供 Spring MVC 的 CORS（`framework.webmvc.cors`）和统一异常处理自动配置。
- 支持标准请求体和无请求体的框架具体上下文请求参数，统一覆盖受保护 Header。AppRequest 的 appId/appPlatform/appVersion 来自 APP_ID/APP_PLATFORM/APP_VERSION，ClientContext.clientId 只来自 CLIENT_ID（X-Client-Id），AuthenticatedSessionContext 来自 USER_ID/SESSION_ID；不读取 X-Channel-Code。缺失 Header 也覆盖为 null。starter 只完成绑定；参数上的 `@Valid`/`@Validated` 负责校验必填契约。
- MVC 统一返回无数据的标准错误响应。[请求绑定或当前 Controller 入参违规](TECH.md#web-校验异常分类)返回 `400/100020`，内部方法参数违规及来源不明的约束异常返回 `500/100000`。请求校验、请求体格式和其他协议拒绝使用对应 Web 入站错误；返回值约束异常与未分类异常返回 `INTERNAL_ERROR/500`。业务异常 `BizException` 保留既有 200 与稳定错误码；`TechException`（含 `FrameworkException`）返回 500 和技术错误标准消息，不透出调用点诊断文本。
- MVC 的 ErrorResponseException 和实现 ErrorResponse 的标准 Servlet 协议异常保留原 HTTP 状态及响应 Header（如 405 的 Allow、415 的 Accept）；Controller 异常翻译不接管 Servlet Filter/Security 链。

[模块目录](../framework-starter-webmvc/) · 基础契约 [`framework-core`](../../framework/docs/SCOPE.md#framework-core)、[`framework-ratelimiter`](../../framework/docs/SCOPE.md#framework-ratelimiter)

### `framework-starter-webflux`

- 提供 reactive 应用的 Controller 请求上下文绑定与 REST 异常翻译自动配置，不依赖 webmvc、gateway 或 Servlet。
- 标准请求体及 reactive 请求体元素均先绑定受保护 Header，再执行入口声明的校验；保留原媒体类型、解码行为和标准请求体使用方式。
- 支持无请求体的四个框架具体上下文请求类型，Header 字段与覆盖语义与 WebMVC 相同；版本声明由入口清洗，starter 不重复 gateway 规则。
- 只在 reactive Web 应用生效，允许替换默认适配能力，并沿用应用已有的消息读取和校验配置；运行时技术由最终服务选择。
- WebFlux 的统一错误响应遵循与 MVC 相同的状态映射；仅处理 Controller 边界：[请求绑定及当前 Controller 入参违规](TECH.md#web-校验异常分类)返回 `400/100020`，内部方法违规、返回值违规及来源不明的约束异常返回 `500/100000`；业务异常 `BizException` 保留错误码及既有 200 响应约定，`TechException`（含 `FrameworkException`）和未分类异常返回 500，ErrorResponseException（包括 ResponseStatusException）保留 HTTP 状态及响应 Header。不接管 WebFilter/Security 拒绝或代理响应。
- 本模块不提供 CORS 自动配置；服务按部署策略配置，不覆盖 Spring Security 或 SCG 的 CORS 行为。

[模块目录](../framework-starter-webflux/) · 基础契约 [`framework-core`](../../framework/docs/SCOPE.md#framework-core)、[`framework-ratelimiter`](../../framework/docs/SCOPE.md#framework-ratelimiter)

## 默认日志边界

- MVC 和 WebFlux 分别以 WARN 记录技术异常、以 ERROR 记录服务端校验异常及未知异常（固定错误码 `100000`）。每个默认处理器按错误码和异常类全名[独立采样](TECH.md#web-异常日志采样)，每级各保留最多 64 个有效组合。同一组合首次立即尝试记录，60 秒内不重复，满额时跳过该级别的新组合。不同实例和级别不共享额度。日志仅包含错误码与类型，不传入异常消息、原因链或原始 Throwable。服务需要堆栈时，应在受控环境验证脱敏和访问限制。
- 日志后端抛出 `RuntimeException` 时仍逐次返回原 HTTP 状态和标准响应。采样不影响业务异常、协议响应或实际审计写入。应用应确保 WebFlux 日志输出不会阻塞事件循环。
- Noop、RabbitMQ 失败回调和 Outbox 故障日志使用 [IntervalCounter](../../framework/docs/SCOPE.md#间隔计数器) 聚合次数。首次立即输出，到期调用计入当次摘要。并发轮换只交付一份摘要，窗口时长按单调时钟计算。各计数字段超过 `Long.MAX_VALUE` 时饱和。摘要领取后不因日志输出失败而重计。详见[事件日志聚合](TECH.md#事件日志聚合)。
- RabbitMQ 成功确认不逐条输出。否定确认与退回按回调实例分别限频，首次及间隔一分钟后的下一次输出窗口计数。退回保留触发输出的 replyCode，省略关联标识、原因原文、交换机与路由键。
- Noop 事件存储和发布器首次收到有效事件时记录 INFO，此后每个实例至少间隔一分钟，由下一次调用输出累计忽略数量和窗口时长。没有定时刷新，尾部计数可能未输出，不能用作精确统计或审计。
- 可靠 Outbox 的补偿摘要与同类故障各自按一分钟窗口汇总。RabbitMQ 队列深度、未确认消息和死信积压由部署侧接入 [Broker 原生监控](TECH.md#rabbitmq-队列监控验收)。应用负责监听器异常分类和重试策略。消息指标、追踪和调度职责见[消息与补偿监控](TECH.md#消息与补偿监控)。
- 可靠 Outbox 记录操作结果、扫描耗时和心跳。应用或数据库监控平台负责[积压监控与告警](TECH.md#outbox-积压监控)。
- 以上仅限定 starter 自身输出。使用方负责 MDC、第三方日志、采集器及存储访问控制。

## 集成测试工程

- `framework-starter-tests` 按能力或完整场景建立独立测试子模块，例如 `framework-starter-outbox-rabbitmq-test`。
- 场景覆盖与手工观测入口见各测试子模块的同名文档；测试组织见[集成测试组织](TECH.md#集成测试组织)。
- `framework-starter-tests` 不随每次常规 `verify` 重复执行；仅在测试子模块的直接或传递依赖发生变更时执行受影响场景。

[模块目录](../framework-starter-tests/)
