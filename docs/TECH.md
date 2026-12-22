# framework-starter 技术设计

本文维护项目专属的依赖、装配与适配设计。对外能力、使用前提、保证与限制以 [SCOPE.md](SCOPE.md) 为准；修改 starter 前按该入口阅读相关设计。

## 技术基线与验证

使用 Java 17。当前开发版本见[根 POM](../pom.xml) 的 `project.version`，技术栈版本由 framework-dependencies 管理，基线为 Spring Boot 3.5.16、Spring Cloud 2025.0.3。[自动配置组织](#自动配置组织)和[持久化信封模式](#持久化信封模式)说明装配及持久化边界。升级 reliable 模式前，先按[仓库迁移说明](#可靠-outbox-仓库迁移)核对认领令牌、条件更新和事务行为。

共享实现约定由工程规范维护：

- [依赖规约](../.agents/skills/develop-service/references/dependency-rules.md)（源：`bp_dependencies.md`）。
- [架构规约](../.agents/skills/develop-service/references/architecture.md)（源：`bp_layered_service.md`）。
- [基础设施规约](../.agents/skills/develop-service/references/infrastructure-interfaces-boot.md)（源：`bp_layered_service.md`）。
- [MapStruct 规约](../.agents/skills/develop-service/references/mapstruct.md)（源：`bp_common_tools.md#MapStruct`）。
- [Java 集合所有权](../.agents/skills/develop-service/references/java-language.md)与[校验规约](../.agents/skills/develop-service/references/service-validation.md)（源：`bp_java.md`、`bp_validation.md`）。

## 升级项目版本

两个工程使用相同版本。以升级到 `0.7.0-SNAPSHOT` 为例，在各自的根目录依次执行以下命令。

1. 在 `framework` 执行 `mvn versions:set -DnewVersion=0.7.0-SNAPSHOT -DgenerateBackupPoms=false`，再执行 `mvn install`。若目标版本已发布且可解析，可跳过这一步。
2. 在 `framework-starter` 执行相同的 `versions:set` 命令，再执行 `mvn -Pintegration-tests validate` 检查所有模块的 POM。

根 POM 的 `framework.version` 引用 `${project.version}`，无需手动修改。Maven 在执行插件前要解析当前版本的 `framework-dependencies`，升级后的构建还需要目标版本。两个工程均启用 `processAllModules`，让不继承根 POM 的独立 BOM 随工程一起升级。

## 模块与依赖

- `framework-starter-*` 生产 module 之间不得相互依赖；每个 starter 只依赖其适配的 `framework-*` 契约和当前技术实现所需的三方依赖。
- 对 `framework-*` 的依赖是 starter 对外能力契约的一部分，使用正常编译依赖；三方技术依赖统一使用 `provided`，由最终引用方决定运行时实现。
- 只有承载具体技术实现时才允许引入对应聚合型 starter，并优先选择能够满足实现的最小依赖。
- `framework-starter-bom` 只管理 starter 版本，不承载运行时代码。
- `framework-starter-tests` 是测试聚合模块，可以按完整场景组合多个 framework 和 starter，不受生产 starter 互不依赖约束。

## 持久化表名升级核对

JPA 先由 Hibernate 生成物理名，再识别后缀并调用共享的 PersistenceTableNaming。保留引用标记，已有前缀不重复添加。MyBatis-Plus 将 SQL 中的表名直接交给同一工具。下表省略前缀，列出两种入口得到相同结果的写法。

| 配置后缀 | JPA 逻辑名 | MyBatis-Plus SQL 表名 | 目标表名 |
| --- | --- | --- | --- |
| `_d_o` | `OrderItemDO` | `order_item_d_o` | `order_item` |
| `_d_o` | `todo` | `todo` | `todo` |
| `_item_detail` | `OrdersItemDetail` | `orders_item_detail` | `orders` |

JPA 兼容 Hibernate 连写的末尾大写 DO（前一个字符为小写字母）及分隔的 `_do`。配置中的连字符和空白按下划线处理，多个单词间的分隔得以保留。此兼容转换只适用于 JPA。空白后缀不裁剪。升级前逐表比对实体名、显式表名、原生成结果和数据库目录，尤其检查旧版可能将 `todo` 截成 `to`、将 `orders_item_detail` 原样保留的情况。若已依赖旧结果，先配置兼容命名策略或安排表名迁移。starter 不执行 DDL。

## 自动配置组织

JSR-310 的 BeanPostProcessor 由静态工厂创建，保留 `jsr310ConverterRegistryPostProcessor` Bean 名及原公开实例方法。在 ConverterRegistry 初始化后注册 Spring Data 日期转换器。

共享的配置归属、条件装配、Bean 复用与绑定约定遵循[架构规约](../.agents/skills/develop-service/references/architecture.md)和[基础设施规约](../.agents/skills/develop-service/references/infrastructure-interfaces-boot.md)。本工程的具体组织如下：

- 能力根配置聚合公共 Bean；由配置项切换的互斥实现使用独立或嵌套的 `*AutoConfiguration`，同一分支的条件集中在配置类上。
- 锁续期与 outbox 异步线程池复用 `TaskExecutionProperties.Pool` 和对应 builder；线程名前缀、拒绝策略和调度策略等技术特有参数单独配置。
- 模式与算法通过可空枚举或条件属性选择；开关使用 `boolean`，不增加表示未配置的 `none` 枚举值。

## 持久化信封模式

`domain-eventstore` 与 `outbox` 采用同构的技术中立持久化结构，两个 starter 均不携带持久化技术注解：

- starter 内提供 `*Envelope` 持久化模型（record）、`*EnvelopePersistenceRepository`、`*EnvelopePersistenceMapper` 契约和默认编排；`OutboxStatus` 等状态枚举保持技术中立。
- 转换契约声明在 `persistence` 包；MapStruct 实现放在契约包的 `mapstruct` 子包，命名 `*MapStructMapper`，通过 `uses` 引入同子包的 `*PayloadConverter` 完成 payload 序列化与反序列化。
- `persistence/*EnvelopeAutoConfiguration` 统一声明 converter 与 mapper Bean（`Mappers.getMapper` 实例化生成实现，`@ConditionalOnMissingBean` 允许替换），由能力配置类 `@Import`。
- payload 序列化/反序列化失败抛 `FrameworkException`，错误枚举由 event-store 或 outbox 能力各自持有；`ObjectMapper` 复用 Spring Boot 自动配置的实例。
- 技术注解 DO、DO↔Envelope 转换 mapper 与 repository 实现由服务或独立技术适配 module 提供（参考 `framework-starter-outbox-jpa-rabbitmq-test` 的 JPA 实现）。

## 模块适配细节

- `NamespaceAutoConfiguration` 装配 `NamespaceResolver`，并提供委托 `ResourceNameResolver` 的 `AbstractKeyResolver` 基类。
- `CosIdIdGeneratorAutoConfiguration` 只在存在 `IdGeneratorProvider` 时提供 `CosIdLongIdGenerator`。
- Spring Integration 锁通过 `RedisLockRegistry` 与 renewal scheduler 适配；续期线程池和 remove-on-cancel 单独配置。Redisson 使用 watchdog，并通过 `RedissonAutoConfigurationCustomizer` 对齐租期配置。
- 消息 converter 通过 `BeanPostProcessor` 注入 `DefaultMessageHandlerMethodFactory`。
- 分区与延迟拓扑分别使用 registry 和 declarer，由 `RabbitTopologyInitializer` 在单例初始化完成后声明。
- outbox 状态时间使用 `Instant`，通过可注入的 `Clock` 获取；异步执行复用 Boot 的 pool 属性模型并独立配置线程名前缀。
- MyBatis-Plus 的 `InnerInterceptor` Bean 经 `orderedStream()` 加入拦截器链。

## Actuator 方法审计

本节定义 `framework-starter-audit-actuator` 的实现。基础模块提供注解、终态记录和写入契约。Starter 编译注解、组装单条记录并将它适配到 Actuator。[基础审计契约](../../framework/docs/SCOPE.md#framework-audit) · [Starter 职责](SCOPE.md#framework-starter-audit-actuator)

```mermaid
flowchart LR
    A["@Audit<br/>方法审计声明"]
    D["AuditDefinition<br/>编译后的方法规则"]
    R["AuditRecord<br/>一次调用的终态记录"]
    E["AuditEvent<br/>Actuator 事件"]
    S["AuditEventRepository"]
    A -->|"应用启动"| D
    D -->|"方法执行前后"| R
    R -->|"AuditRecorder 写入"| E
    E -->|"同步写入并确认"| S
```

### 启动时从 @Audit 编译 AuditDefinition

Starter 扫描审计方法，校验代理入口和受支持的同步返回形态。每个方法编译一份不可变的 `AuditDefinition`，启动后由各次调用复用。

```java
record AuditDefinition(
        Expression resourceType,
        Expression action,
        Expression correlationId,
        Map<String, Expression> input,
        Expression returnFailureWhen,
        Map<String, Expression> onReturnSuccess,
        Map<String, Expression> onReturnFailure
) {}
```

`resourceType`、`action` 编译后必有表达式。`correlationId`、`returnFailureWhen` 可为空。构造时将三个字段映射复制为保留声明顺序的只读映射，空映射表示没有选取字段。

| 属性 | 启动期规则 | 求值方式 |
| --- | --- | --- |
| `resourceType` | 检查注解中的非空声明，并编译固定值或模板。 | 固定值如 `gateway-config`，动态模板如 `#{#cmd.resourceType}`。调用前求得非空白字符串。 |
| `action` | 优先编译显式声明。留空时调用 `AuditActionResolver`，将解析出的动作标识保存为字面量表达式。补齐失败时报告方法并拒绝启动。 | 与 `resourceType` 使用相同的模板语法。调用前求得非空白字符串。 |
| `correlationId` | 声明时编译普通 SpEL。 | 调用前从具名入参取值，例如 `#cmd.correlationId`。 |
| `input` | 校验 `Audit.Field.name` 与 `value`，检查同一映射的键是否重复，再编译取值表达式。 | 调用前从具名入参取值，例如 `#cmd.version`。 |
| `returnFailureWhen` | 显式值优先。留空时采用匹配的 `AuditFailureProfile` 默认条件。 | 正常返回时以原始返回值为根求取布尔值。 |
| `onReturnSuccess` | 校验并编译字段映射。 | 正常返回且判为成功时，以原始返回值为根取值。 |
| `onReturnFailure` | 显式的字段映射整体生效。留空时采用匹配的 `AuditFailureProfile` 默认字段。 | 正常返回且判为失败时，以原始返回值为根取值。 |

HTTP 自动配置提供 `HttpAuditActionResolver`，从 Controller 方法级 HTTP 映射的 `name` 取得动作，例如 `@PostMapping(name = "gateway.draft.publish")`。应用可注册自己的 `AuditActionResolver`。

声明引用具名参数时，Starter 通过 `ParameterNameDiscoverer.getParameterNames(method)` 检查方法参数名是否可用，并校验所引用的名称。Java 方法使用 `-parameters` 保留参数名。各表达式由 Spring 在启动时解析，执行时使用只读的 SpEL 求值上下文。

自动配置提供 `Result<T>` Profile 和普通返回值的默认 Profile，按方法声明的返回类型在启动时选择。具体返回类型的规则优先于默认 Profile。

| Profile | 默认 `returnFailureWhen` | 默认 `onReturnFailure` |
| --- | --- | --- |
| `Result<T>` | `!success`，沿用 `Result.isSuccess()` 的判定。 | 以原始 `Result` 为根，从 `code`、`message` 提取 `errorCode`、`errorMessage`。 |
| 普通返回值 | 空，正常返回默认成功。 | 空映射。 |

例如以下发布方法通过 HTTP 映射补齐 `action`，通过 `Result<T>` Profile 补齐返回失败判定和出参映射。

```java
@PostMapping(path = "/draft/publish", name = "gateway.draft.publish")
@Audit(
    resourceType = "gateway-config",
    correlationId = "#cmd.correlationId",
    input = @Audit.Field(name = "version", value = "#cmd.version"),
    onReturnSuccess = @Audit.Field(name = "newVersion", value = "data.version")
)
public Result<Publication> publish(PublishCommand cmd) {
    return commands.publish(cmd);
}
```

### 每次调用从 AuditDefinition 组装 AuditRecord

方法执行前，Starter 在具名参数上下文中求出 `resourceType`、`action` 和可选的 `correlationId`。操作者从可信身份来源取得。`input` 在调用前提取并冻结，记录保留方法实际收到的值。

方法执行完成后，先检查是否抛出异常，再选择结果分支。

| 执行结果 | `outcome` | `payload.output` |
| --- | --- | --- |
| 抛出异常 | `FAILURE` | 直接进入默认异常规则。审计侧将异常归一为 `BaseException`，读取 `getErrorCode()` 和 `getErrorMessage()`。框架异常沿用这两个字段，其他异常按框架内部错误记录。 |
| 正常返回且 `returnFailureWhen` 为 `true` | `FAILURE` | 以原始返回值为根，执行 `onReturnFailure`。 |
| 正常返回且条件为 `false`，或补齐后仍为空 | `SUCCESS` | 以原始返回值为根，执行 `onReturnSuccess`。 |

方法结束时用 `Clock.instant()` 记录时间，选定分支后冻结 `output`，并组装一条 `AuditRecord`。`payload` 包含 `input` 和 `output` 两个子映射，有关联标识时写入同级的 `correlationId`。两个子映射各自拥有载荷键，例如可分别记录调用前后的 `version`。组装完成后，记录可独立交给写入适配器。

`AuditProxyRegistrar` 与事务基础设施共用 Spring 自动代理创建器。Advisor 在创建代理时匹配注解，`AuditInterceptor` 在调用时按目标类和具体方法查询已发布的索引。每次调用独立创建只读 SpEL 上下文，入参和返回值不会缓存到方法定义中。

`AuditSnapshot` 复制字符串键映射、集合和数组，输出嵌套只读映射与列表。日期转换为 Instant，枚举取名称。单次审计共享 1,024 个值和 16,384 字符的预算，拒绝未知复杂对象、过深嵌套（上限 32 层）和保护后重名的键。调用前快照失败阻止执行，调用后普通异常计入 completion 故障。

敏感字段按键名和取值表达式遮蔽，敏感表达式或空白关联标识省略。文本保护覆盖主体、资源、动作、关联标识、字段与嵌套映射、返回结果和异常公开消息。可注册一个 `AuditValueProtector` 处理业务文本，随后仍执行默认规则。默认识别 accessKey、privateKey、credential 等凭据赋值、带标签的证件和地址、内地手机号、邮箱、18 位证件号码和长卡号。整数、浮点数及高精度数值同样经过保护，未命中时保留原数值类型。规则可能误判长数字标识，也无法识别所有自由文本。需要唯一定位操作者时应使用稳定的非敏感主体编号。禁止把完整请求或响应作为字段传入。

### 写入时从 AuditRecord 转换 AuditEvent

Actuator 写入适配器实现 `AuditRecorder`。它接收终态记录，转换为 Actuator `AuditEvent`，并同步交给 `AuditEventRepository` 写入。

| `AuditEvent` 属性 | 组装规则 |
| --- | --- |
| `timestamp` | 取 `AuditRecord.getTimestamp()`，重放时沿用原记录的时间。 |
| `principal` | 取 `AuditRecord.getPrincipal()`。 |
| `type` | 拼接 `resourceType.action.outcome`，其中终态值为 `SUCCESS` 或 `FAILURE`。 |
| `data` | 直接使用 `AuditRecord.getPayload()`。 |

示例调用由 `user-42` 发起，提交版本 `12` 并发布出版本 `13`，最终事件如下。

```yaml
timestamp: "2026-12-16T08:30:00Z"
principal: user-42
type: gateway-config.gateway.draft.publish.SUCCESS
data:
  correlationId: op-123
  input:
    version: 12
  output:
    newVersion: 13
```

默认写入器直接调用 `AuditEventRepository.add`，不再发布 Spring 审计事件。时钟优先使用应用的 `Clock`，缺省使用 UTC。故障诊断按阶段和异常类型限频，首条立即输出，此后由间隔至少一分钟的下一次故障输出累计次数与窗口时长。每个拦截器最多区分 32 组，余下类型按阶段归入 other。尾部计数不定时刷新。逐次写入和失败指标不采样，不输出异常原文及堆栈。计数器 `framework.audit.failures` 的 `stage` 为 `completion`、`write` 或 `handoff`，优先使用应用的 MeterRegistry，否则使用 Micrometer 全局注册表。未配置指标后端时需自行接入。使用方负责可靠存储、补写与告警。

写入器在仓库确认后返回。装配应保证同一条审计事件只有一个仓库写入方。方法执行后的审计构造或写入发生普通异常时通过回退日志与指标观测，调用方收到原返回值或异常。Error 继续传播，可能覆盖原结果。Gateway 快照审计的归档、补写和去重由其持久化适配器负责。[Gateway 管理审计](../../gateway/docs/TECH.md#管理-http-审计)

### 审计失败交接与消费方迁移

启用 `framework.audit.enabled=true` 后，要求逐条可靠交接的服务还应配置 `framework.audit.handoff-required=true`，并注册唯一可注入的 `AuditFailureHandoff`。默认值为 false，保留旧接入方式。仅注册 Bean 也会启用交接。部署时先准备好存储和去重键，再切换写入方。

- 配置交接后，调用前由 JDK UUID 生成一次性技术投递标识。主记录及交接载荷均使用同一个字符串 `auditDeliveryId`。它独立于外部 correlationId。未配置交接时，原载荷字段保持不变。
- `WRITE` 表示主写入未获确认。主库可能已提交。使用冻结后的完整载荷和原终态，先按投递标识查询主库，再补写缺失记录。主库和交接库均应有唯一约束，重试冲突须核对内容，不能覆盖已确认的不同记录。
- `COMPLETION` 表示终态记录构造失败。交接仅包含受保护的主体、时间、资源、动作、输入、可选关联标识和投递标识，不包含 output。已知结果按原值保留，结果尚未判定时为 null。时钟不可用时使用系统时间记录故障。须根据权威业务记录核对，禁止猜测终态或重新执行业务方法。
- `accept` 必须独立于调用方事务，以独立提交或等价的持久化确认为返回条件。应配置访问超时、最小权限、加密、留存、补写退避与人工处置。不要给交接处理器或写入器自身加方法审计。交接不包含异常对象、原始入参或业务返回对象。
- 主通道与交接通道均失败时保留业务返回值或异常，原阶段和 `handoff` 均计一次失败。应立即告警并对账。启动校验仅能确认 Bean 可用，不能证明存储成功。同步交接也无法消除进程在调用和持久化之间终止的窗口。需要强事务保证的服务仍需在业务事务中持久化审计意图。

**Gateway 等旧调用方的升级顺序**

1. 配套升级 framework 与 starter 的依赖管理。主体解析器改用 `com.cloud.framework.starter.audit.actuator.AuditPrincipalResolver` 的 `resolve()`，从认证上下文取稳定主体。保留 `-parameters`。
2. 旧 `inputPayload` 改为 `input`，具名参数以 `#` 引用。旧 `outputPayload` 按终态拆分。对于 `Result<T>` 成功返回，从 `data` 读取字段，失败沿用公开错误码和消息。以同步管理发布方法为例：

```java
@Audit(resourceType = "INGRESS_DRAFT", action = "gateway.draft.publish",
        input = @Audit.Field(name = "revision", value = "#request.expectedSourceRevision"),
        onReturnSuccess = {
                @Audit.Field(name = "outcome", value = "data.outcome"),
                @Audit.Field(name = "snapshotVersion", value = "data.snapshotVersion")})
```

3. 方法审计写入器使用 `AuditRecorder<AuditRecord>`。原先接收 Actuator `AuditEvent` 的安全及快照审计通道应保留独立适配器或直接使用 `AuditEventRepository`，不要强制转型或让两个写入方重复记录。响应式入口仍应在响应完成边界处理。
4. 新旧注解无法通过替换 JAR 自动迁移。切换前在消费工程验证编译、认证主体、成功与失败返回、异常、主库未确认、交接去重及回滚。回退时同时回退契约和消费方，保留待核对记录。starter 测试只验证迁移后的代表性声明。

## Outbox 与分区发布

`OutboxBatchValidator` 负责两种 Outbox 追加入口的单聚合约束。通用分区发布器只执行事件契约校验，逐条使用事件自身的目的地、标识 Header 和分区键，不对目的地重新分组。为保留 RabbitMQ 的强制确认要求，`publishAll` 每次向 `PartitionedOperations.convertAndSendBatch` 提交一个事件。单条接口 `convertAndSend` 在未启用确认时允许原生发送，直接复用它会失去原有保护。

### 历史事件重放

默认转换器根据持久化类名解析实现 `IntegrationEvent` 的类型。类名或载荷字段变更时，应用可注册 `com.cloud.framework.starter.outbox.persistence.HistoricalEventReader`，用 `eventClassName()` 精确匹配历史全限定名，`read(String payload)` 仅从原载荷恢复事件。每个类名限一个读取器，重名启动失败。同名多版本须在同一读取器内区分，读取器优先于当前类，必须同时覆盖仍在写入的格式。读取失败不会回退到其他解析方式。自定义转换器自行处理版本路由。

认领后、首次发送前，发布器核对批次归属、从零连续的批内顺序和事件 ID 唯一性，逐条严格比较信封与载荷的 eventId、eventType、aggregateType、aggregateId 和 occurredAt。类重命名后若使用默认类简单名作为事件类型，需显式保留旧业务类型。时间按 Instant 精确比较，不对精度损失做自动容差。H2 示例使用纳秒精度；生产表、序列化和读取必须采用一致精度。旧数据已丢精度时应先核对原始载荷再迁移。

类缺失、格式不兼容或身份不符沿用 `DESERIALIZATION_FAILED`（100501）和现有重试及耗尽规则。异常批次不发送任何前缀，不自动改写历史载荷。上线前应在隔离环境用各版本存量样本验证读取、Header、时间和消费去重。先部署可兼容新旧载荷的消费方及重放端，再切换生产方。回滚前暂停写入和补偿，核对在途及已确认记录，保留旧读取器直至历史重放窗口结束。

## 可靠 Outbox 仓库迁移

可靠模式要求仓库实现 `OutboxClaimRepository`。它扩展原有的 `IntegrationEventOutboxEnvelopePersistenceRepository`，原接口仍可编译，依赖旧状态更新方法的实现无法直接启用新版可靠模式。不要把新接口委托给缺少令牌条件的旧 SQL。参考 [JPA 测试适配器](../framework-starter-tests/framework-starter-outbox-jpa-rabbitmq-test/src/test/java/com/cloud/framework/starter/outbox/jpa/rabbitmq/test/persistence/)。

1. 在服务侧为记录增加可空的认领令牌列，能保存 36 字符 UUID。保留事件 ID 唯一约束、批次顺序和原始载荷。为批次条件更新及状态、更新时间、批次 ID 扫描检查索引和执行计划。
2. 在同一业务事务中只插入新事件，重复 ID 不得覆盖旧记录。批次提交后成员固定。读取整个批次按 `batchSequence` 升序。不得在事务中执行网络发布，也不要在提交回调的原线程中同步执行发布任务。
3. 每个状态变更使用独立短事务。认领匹配整批 `PENDING`、空令牌及原重试次数，写入 `PUBLISHING`、新令牌和认领时间。完成、失败和过期回收均匹配 `PUBLISHING`、批次 ID、令牌及原重试次数。零命中表示已失去所有权，部分命中必须抛出异常并回滚。成功清除令牌和失败摘要，整批写入 `PUBLISHED` 和发布时间。
4. 暂停旧发布器、补偿入口及写入，等待在途发送结束。核对没有令牌的历史 `PUBLISHING` 批次与 broker 结果，确认可重放后再整批恢复；检查每批状态、重试次数和顺序是否一致。切换所有实例后恢复流量。新旧写入者不能混跑。回滚时同样先停写并清理在途认领，保留新增列。
5. 以已提交的批次状态作为检查点。查询只返回整批可处理的记录，必须先按批次核对总行数、状态、令牌和非负重试次数，再排序和分页。待发布批次要求全批待发布且无令牌，按最早更新时间和批次 ID 排序。过期批次要求所有行均在截止时间前、处于发布中且持有同一非空令牌，按最早认领时间和批次 ID 排序。两类查询均要求全批重试次数一致。每轮各取一个有界页。重试次数已达到下调后上限的待发布批次仍要认领并标记为 `FAILED/RETRY_LIMIT_REACHED`，不发送、不重复计次。已有补偿次数的记录由扫描接管。
6. 仓库必须实现 `prepareClaim(batchId, token)`，仅投影全批条数及一致的重试次数，确认全批待发布且没有令牌。旧的整批读取默认方法已移除，升级前补齐实现并重新编译，旧二进制缺少实现时可靠模式装配失败。预查不授予所有权，认领仍依赖数据库条件更新。仅在认领成功且未超限后按批次 ID 读取完整载荷。适配器须支持两种新增失败原因。
7. 上线前核对历史批次规模、失败原因列容量以及各实例的重试上限。超过单批上限的历史记录凭令牌整批转为 `FAILED/BATCH_TOO_LARGE`。先核实已送达的事件及消费幂等状态，再由服务侧处置失败批次，禁止直接拆分或盲目重放。
8. 异常批次不占用正常分页名额，保留原记录供人工核对。可实现 `hasInconsistentBatches()` 做有界探测。示例 JPA 适配器检查混合状态、令牌异常、重试次数不一致或达到整数极限等情况。扫描预算允许时每轮最多报告一次 `framework.outbox.operations{outcome="inconsistent_batch"}`，含义为发现异常的扫描次数。未实现探测时须另设巡检。核实 Broker、消费去重记录与持久化状态后按整批修复，恢复一致后自动重新纳入后续扫描。

可靠发布按原始顺序反序列化并校验完整批次，逐条调用 `publishAll`。认领前启动单调时钟计量租约。扫描剩余时间不足时不开始新认领。每次发送前，剩余租约或扫描预算小于等于发送预留时间时停止。批内停止按当前发布路径的失败规则恢复整批，补偿失败计次。已确认的前缀会再次发送。最后一次确认成功后仍执行带令牌的条件提交，避免仅因耗时超预算而丢弃确认。预算不强行取消阻塞调用，整批正常耗时必须能容纳在租约和扫描预算内。

| 持久化原因 | 原子处理 |
| --- | --- |
| `SIGNAL_FAILED` | 释放本次认领，恢复待发布。即时重试遵循 Spring Retry 策略，不消耗补偿次数。 |
| `FALLBACK_FAILED` | 补偿发布失败，次数加一，未耗尽时恢复待发布。 |
| `LEASE_EXPIRED` | 整批认领时间早于截止点时按原令牌回收，次数加一。 |

补偿耗尽时同一事务写入 `FAILED` 和失败时间，禁止在 `lastError` 保存异常原文。更新失败时依赖后续租约回收。监控最老待发布年龄、过期数量、失败终态和扫描耗时，调度端负责调用频率、超时、报警和日志保留。租约需覆盖整批串行确认和状态提交耗时，节点时钟应同步。broker 已确认但数据库尚未提交时崩溃仍会重放，消费方必须按事件 ID 幂等。

## 消息与补偿监控

应用提供可唯一解析的 MeterRegistry，RabbitMQ 观测另需 Micrometer Observation 类。无指标后端时不要求应用引入 Actuator。默认配置不创建调度线程。各实例的计数可按窗口求和，共享数据库或队列的深度取最新有效样本，避免跨实例重复累计。

| 名称 | 采集与含义 |
| --- | --- |
| `framework.rabbitmq.publisher` | publisher-confirm 模式按回调结果 `ack`、`nack`、`returned` 累加。退回后仍可能确认，不可相加作为发送量。 |
| `framework.rabbitmq.ready`、`framework.rabbitmq.dead.letters` | 调用 `RabbitMonitor.refresh()`，通过 AmqpAdmin 汇总已配置分区队列及死信队列的就绪消息数。排除未确认消息，需结合 Broker 的未确认量和消费速率判断消费滞后。采样失败返回 false，已有读数变为 NaN。未启用死信时死信读数为 NaN。 |
| `framework.outbox.operations` | 按固定 outcome 记录发布批次、即时重试、信号耗尽或拒绝、补偿重试、租约回收、更新失败、隔离、扫描失败和超时。同一批次可以产生多种结果。 |
| `framework.outbox.scan` | 每轮补偿的耗时，排除后续指标采样。 |
| `framework.outbox.pending`、`framework.outbox.publishing`、`framework.outbox.failed`、`framework.outbox.oldest.pending.seconds` | 扫描后调用仓库的 `backlog()` 获取批次数和最老待发布年龄。空 Optional 表示没有采样能力，读数为 NaN。有效期内最老年龄随时钟增长。示例 JPA 实现按批次去重，不读取载荷。 |

首次扫描或队列采样时注册对应仪表。时间戳均为 Unix 秒。监控应同时检查指标缺失、心跳超时和样本失效。

| 监控项 | 读数 |
| --- | --- |
| `framework.outbox.scan.last.seconds`、`framework.rabbitmq.sample.last.seconds` | 最近一次扫描结束或队列探测开始的时间，包含失败尝试。 |
| 两个前缀 `framework.outbox`、`framework.rabbitmq` 下的 `.sample.last.success.seconds`、`.sample.valid`、`.sample.failures` | 最近一次完整采样的时间、当前是否有效（1 或 0）、累计采样失败次数。空 Optional 不计为异常。 |

查询异常、队列缺失、时钟回退到样本时间之前或达到最大样本年龄时，对应的整组积压读数为 NaN。下一次完整采样恢复读数。采集端读取仪表时不会查询数据库或 Broker。`framework.outbox.integration-event.recovery.sample-max-age-millis` 和 `framework.rabbitmq.metrics.sample-max-age-millis` 默认均为 180000，必须为正数，建议覆盖多个采样周期。

队列采样默认由应用调用。要启用内置定时采样，提供可唯一解析的 TaskScheduler、MeterRegistry、AmqpAdmin 和分区拓扑，设置 `framework.rabbitmq.metrics.sampling-enabled=true`。`framework.rabbitmq.metrics.sample-interval-millis` 默认 60000，须大于零且小于最大样本年龄。首次延迟一个间隔，后续从上次完成起计时，容器销毁时取消任务。Outbox 仍由应用调度补偿扫描。

在应用提供 ObservationRegistry 和处理器后，`framework.rabbitmq.publish` 覆盖框架发送调用，`framework.rabbitmq.confirm` 单独记录单条或整批等待确认的耗时。带事件 ID 的 `framework.rabbitmq.event` 在框架发送结束时记录发布结果，直接使用 RabbitTemplate 时仅记录发送前的观测点。分区监听器按每次执行尝试记录耗时和异常。框架观测仅保留异常类型名，原异常继续交给调用方。方向是低基数维度，事件 ID、聚合 ID 和交换机的 SHA-256 摘要只放入高基数字段。摘要可关联，仍需限制访问。

跨进程传播依赖 Spring AMQP 原生观测。应用需配置追踪桥接和传播处理器，开启 `spring.rabbitmq.template.observation-enabled` 及所用监听器的观测（如 `spring.rabbitmq.listener.simple.observation-enabled`）。框架不写自定义追踪头。应用可以启用 `spring.rabbitmq.listener.simple.retry.enabled` 并通过面向 LISTENER 的 RabbitRetryTemplateCustomizer 配置可重试异常、次数和退避。业务异常分类由应用负责，需配合拒绝且不重排的恢复策略和死信拓扑，避免永久错误循环投递。

建议按调度周期检查采样成功和扫描心跳，重点告警持续增长的积压与最老年龄、新增死信、NACK、退回、重试耗尽及更新失败。队列探测和数据库聚合需配置访问超时。补偿摘要记录调用方执行、全分区、最近批次上限、处理尝试数、发布数、错误数和预算受限次数。首次立即输出，后续按一分钟窗口在下一次触发时输出，尾部可能尚未刷新。外部调度器记录实际执行器与分片。精确计数以指标和持久化状态核对。

## RabbitMQ Header 保存边界

分区与延迟消息的 Header 工厂会返回可重复调用的 `MessagePostProcessor`。工厂在返回回调前保存独立、不可修改的 Map 容器快照，template 和 publisher 不重复复制。后续修改输入 Map 或前一条消息的 Header 容器不会影响该回调。

Header 参数允许 null，按空 Map 处理；值仍按原协议透传，允许 null 值，可变值对象保持共享。这里不使用拒绝 null 值的 `Map.copyOf`，也不为复制新增 framework-core 依赖。独立 `LinkedHashMap` 副本的不可修改包装仅保证容器隔离，不承诺值对象的深度不可变。分区键仍由回调最后写入，不改变原 Map。

## framework 协作位置

基础模块的包结构与适配边界见 [framework 技术设计](../../framework/docs/TECH.md#kernel-与-core-能力包)。

- 错误码基础、异常与 Require 引用 `framework-kernel`；请求模型引用 `framework-core.request`，响应信封引用 `framework-core.response`，HTTP Header 与 Web 入站错误引用 `framework-core.http`。


## WebFlux 请求绑定

- `AppRequestWebFluxAutoConfiguration` 在 RequestMappingHandlerAdapter 初始化前装饰其现有 HttpMessageReader；保留消息读取器的媒体类型、服务端提示和解码行为，在解码后绑定 Header，再由 Spring 标准 `@RequestBody` 解析器执行校验。不替换默认参数解析链，不增加请求体注解；普通对象、Mono/Flux 元素均使用同一流程。

## 集成测试组织

`framework-starter-tests` 按能力或完整场景建立测试子模块。子模块只声明 test scope 依赖，不加入 `framework-starter-bom`，不安装或发布测试制品。场景结构、同名文档、手工观测和 Failsafe 执行遵循[集成测试规约](../.agents/skills/test-integration/references/integration-testing.md)，仅在冒烟阶段执行受影响场景。根 POM 通过 `integration-tests` profile 聚合测试工程，常规 verify 只执行生产模块的单元测试。日志场景使用独立 Logback 环境，Redis 与 RabbitMQ 场景使用 Testcontainers。详见[验证选择](#验证选择)。

## Web Controller 适配

- MVC 的 `AppRequestBodyAdvice` 处理请求体，`AppRequestArgumentResolver` 处理无请求体上下文参数，两者复用 `AppRequestHeaderBinder`。
- `WebMvcExceptionHandler` 与 `WebFluxExceptionHandler` 的 `failure`、`validationFailure`、`httpFailure` 统一返回 `ResponseEntity<Result<Void>>`；对外状态与错误语义见 [WebMVC](SCOPE.md#framework-starter-webmvc) 和 [WebFlux](SCOPE.md#framework-starter-webflux)。

## 验证选择

常规执行 `mvn clean verify`。集成测试从工程根目录执行 `mvn -Pintegration-tests -pl :测试模块名 -am verify`，完整回归执行 `mvn -Pintegration-tests clean verify`。按模块查看环境、预期结果和手工观测方法。

- [Redis 锁](../framework-starter-tests/framework-starter-lock-redis-test/README.md)
- [延迟消息](../framework-starter-tests/framework-starter-message-rabbitmq-delayed-test/README.md)
- [直接发布与分区](../framework-starter-tests/framework-starter-outbox-rabbitmq-test/README.md)
- [JPA 可靠发布与恢复](../framework-starter-tests/framework-starter-outbox-jpa-rabbitmq-test/README.md)
- [同步方法审计](../framework-starter-tests/framework-starter-audit-actuator-test/README.md)
- [日志输出](../framework-starter-tests/framework-starter-logging-test/README.md)

## 测试镜像选择

本地重构时在工程根目录执行 `python3 framework-starter-tests/verify_local_images.py`。需要 Python 3.9+、Docker CLI 和可用的 Docker 服务，确保 Docker CLI 和 Testcontainers 连接同一环境。

1. 脚本读取[测试父 POM](../framework-starter-tests/pom.xml) 中的 `test.rabbitmq.image` 和 `test.redis.image`，优先使用与 Docker 服务架构匹配的本地固定版本。
2. 固定版本缺失时，按主、次、补丁版本号从高到低查找同仓库、同变体、同架构的正式版本。RabbitMQ 保留 `-management`，Redis 使用标准版。跳过浮动、预发布和其他变体标签。候选版本可以低于原版本。没有可用候选时才拉取原固定版本。Docker 查询失败直接退出。
3. 临时覆盖两个属性执行 `mvn -Pintegration-tests clean verify`。全部场景通过且 Failsafe 报告中的镜像属性与候选一致后，才更新父 POM 中发生变化的版本。测试失败、场景跳过、报告缺失或执行中 POM 被编辑时不写回。应用升级前仍需确认生产版本与 CI 架构。
4. CI 和定向 Maven 命令默认严格使用固定版本，缺失时由 Testcontainers 拉取，不自动更新文件。可用 `-Dtest.rabbitmq.image=...` 或 `-Dtest.redis.image=...` 临时覆盖。IDE 直接执行容器测试时须将对应属性作为 JVM 参数传入。

脚本的离线回归使用 `python3 -B -m unittest discover -s framework-starter-tests -p 'test_verify_local_images.py'`，不会访问 Docker 或下载镜像。

## 发布前检查

先按[测试镜像选择](#测试镜像选择)核对本地镜像。以下命令在仓库根目录执行，使用 JDK 17、Maven 3.9、Python 3.9+ 和 Docker。新建隔离仓库用于安装和消费，本机已有的基础契约及三方依赖可从只读后备仓库解析。自定义本地仓库时替换后备路径。每一步成功后再执行下一步。

```bash
repo="$(mktemp -d)"
export MAVEN_ARGS="-Dmaven.repo.local.tail=$HOME/.m2/repository"
mvn -Dmaven.repo.local="$repo" -Pintegration-tests clean install
mvn -Dmaven.repo.local="$repo" dependency:tree -Dscope=compile
python3 -B framework-starter-tests/verify_consumers.py "$repo"
python3 -B -m unittest discover -s framework-starter-tests -p 'test_verify_*.py'
```

- [消费验证脚本](../framework-starter-tests/verify_consumers.py)核对 reactor、已安装 BOM、生产 JAR 和测试模块安装隔离。随后生成 Maven 依赖清单并调用[直接依赖检查](../framework-starter-tests/check_dependencies.py)，按解析出的类检查生产、单元和集成测试的显式 Java 导入。该静态检查不涵盖反射、字符串或全部全限定名。生产 starter 之间禁止直接依赖，第三方库由消费方提供。测试使用的 JUnit API、参数化支持、引擎及其他库按需声明 test 作用域。
- 脚本在临时目录建立 13 个独立类路径，导入两份管理 POM，按[接入约定](SCOPE.md#使用方依赖)无版本号引入对应 starter 和所需技术栈。逐个编译、加载自动配置并运行最小调用，检查只解析当前安装的单个 starter。MyBatis-Plus 额外使用 H2 执行表名改写后的插入和查询。探针不验证真实生产方言、CosId 多节点分配及物理时钟回拨、XXL-JOB 管理端注册或外部服务迁移。
- 正式发布时在相同命令上追加 `--release`，即 `python3 -B framework-starter-tests/verify_consumers.py "$repo" --release`。项目、BOM 或解析的 JAR 依赖含 SNAPSHOT 时检查失败。开发快照回归不能替代正式版本验收。核对依赖树、真实环境和消费方迁移结果后再发布。
