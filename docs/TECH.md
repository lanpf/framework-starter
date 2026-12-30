# framework-starter 技术设计

本文维护项目专属的依赖、装配与适配设计。对外能力、使用前提、保证与限制以 [SCOPE.md](SCOPE.md) 为准；修改 starter 前按该入口阅读相关设计。

## 技术基线与验证

使用 Java 17。当前开发版本见[根 POM](../pom.xml) 的 `project.version`，技术栈版本由 framework-dependencies 管理，基线为 Spring Boot 3.5.16、Spring Cloud 2025.0.3。[自动配置组织](#自动配置组织)和[持久化信封模式](#持久化信封模式)说明装配及持久化边界。使用 reliable 模式时，按[仓库契约](#可靠-outbox-仓库契约)核对认领令牌、条件更新和事务行为。

共享实现约定由工程规范维护：

- [依赖规约](../.agents/skills/develop-service/references/dependency-rules.md)（源：`bp_dependencies.md`）。
- [架构规约](../.agents/skills/develop-service/references/architecture.md)（源：`bp_layered_service.md`）。
- [基础设施规约](../.agents/skills/develop-service/references/infrastructure-interfaces-boot.md)（源：`bp_layered_service.md`）。
- [MapStruct 规约](../.agents/skills/develop-service/references/mapstruct.md)（源：`bp_common_tools.md#MapStruct`）。
- [Java 集合所有权](../.agents/skills/develop-service/references/java-language.md)与[校验规约](../.agents/skills/develop-service/references/service-validation.md)（源：`bp_java.md`、`bp_validation.md`）。

## 升级项目版本

当前 [framework](../../framework/pom.xml) 与 [framework-starter](../pom.xml) 均使用 `0.7.0-SNAPSHOT`。starter 根 POM 的 `framework.version` 引用 `${project.version}`，由同版本的 `framework-dependencies` 导入 `framework-bom`。本地 framework 代码变更后，即使版本号不变，也要重新安装制品，再用同一 Maven 本地仓库构建 starter。

从 framework-starter 根目录执行以下命令，完整集成测试需要 Docker。

```bash
(cd ../framework && mvn clean install && mvn -f framework-tests/pom.xml clean verify)
mvn -Pintegration-tests clean install
mvn -Pintegration-tests dependency:tree -Dincludes=com.cloud
```

后续升级时，先在 framework 根目录执行 `mvn versions:set -DnewVersion=目标版本 -DgenerateBackupPoms=false`，单独核对未纳入根聚合构建的 `framework-tests/pom.xml` 的父版本，再安装新版本。随后在 starter 根目录启用 `-Pintegration-tests` 执行相同的版本更新，检查独立 BOM、测试父 POM 和全部测试子模块。Maven 执行版本插件前需要能解析原版本的 `framework-dependencies`。升级后按[发布前检查](#发布前检查)验证实际消费版本。

## 模块与依赖

- `framework-starter-*` 生产 module 之间不得相互依赖；每个 starter 只依赖其适配的 `framework-*` 契约和当前技术实现所需的三方依赖。
- 对 `framework-*` 的依赖是 starter 对外能力契约的一部分，使用正常编译依赖；三方技术依赖统一使用 `provided`，由最终引用方决定运行时实现。
- 只有承载具体技术实现时才允许引入对应聚合型 starter，并优先选择能够满足实现的最小依赖。
- `framework-starter-bom` 只管理 starter 版本，不承载运行时代码。
- `framework-starter-tests` 是测试聚合模块，可以按完整场景组合多个 framework 和 starter，不受生产 starter 互不依赖约束。

## 持久化表名约定

[JPA 命名策略](../framework-starter-persistence-jpa/src/main/java/com/cloud/framework/starter/persistence/jpa/naming/PersistencePhysicalNamingStrategy.java)先由 Hibernate 生成物理名。只对配置的后缀去除下划线、连字符和空白字符，并转成小写。随后由共享的 `PersistenceTableNaming` 按字面裁剪一次匹配的末尾，再补上尚未存在的前缀。保留表名的引用标记。后缀为空或仅含空白时不裁剪。

下面以 `app_` 为前缀。默认配置 `_d_o` 适用于以大写 `DO` 结尾的实体名。匹配不判断单词边界，物理名中剩余的分隔符也会保留。

| 配置后缀 | JPA 逻辑名 | Hibernate 物理名 | 最终表名 |
|---|---|---|---|
| `_d_o` | `OrderItemDO` | `order_itemdo` | `app_order_item` |
| `_d_o` | `todo` | `todo` | `app_to` |
| `_d_o` | `order_item_do` | `order_item_do` | `app_order_item_` |
| `_d_o` | `order_item_d_o` | `order_item_d_o` | `app_order_item_d_o` |
| `_item_detail` | `OrderItemDetail` | `order_item_detail` | `app_order_item_detail` |

MyBatis-Plus 将 SQL 表名和配置后缀原样交给共享工具。例如默认配置下，SQL 中的 `order_item_d_o` 与 JPA 实体 `OrderItemDO` 都得到 `app_order_item`。两种入口共用表时请先核对最终表名，starter 不执行 DDL。见[命名测试](../framework-starter-persistence-jpa/src/test/java/com/cloud/framework/starter/persistence/jpa/naming/PersistencePhysicalNamingStrategyTest.java)。

## 自动配置组织

审计拦截器和可靠 Outbox 直接注入 [Clock](SCOPE.md#framework-starter-autoconfigure)。应用负责组合模块，缺少可注入的 Clock 时相关 Bean 创建失败。

[JSR-310 自动配置](../framework-starter-autoconfigure/src/main/java/com/cloud/framework/starter/autoconfigure/conversion/Jsr310ConversionAutoConfiguration.java)使用同名静态 `@Bean` 方法创建 `jsr310ConverterRegistryPostProcessor`，避免为注册后处理器而提前创建配置类。后处理器在 `ConverterRegistry` 初始化后注册 Spring Data 日期转换器。

共享的配置归属、条件装配、Bean 复用与绑定约定遵循[架构规约](../.agents/skills/develop-service/references/architecture.md)和[基础设施规约](../.agents/skills/develop-service/references/infrastructure-interfaces-boot.md)。本工程的具体组织如下：

- 能力根配置聚合公共 Bean；由配置项切换的互斥实现使用独立或嵌套的 `*AutoConfiguration`，同一分支的条件集中在配置类上。
- 锁续期与 Outbox 异步线程池复用 `TaskExecutionProperties.Pool` 和对应 builder；线程名前缀、拒绝策略和调度策略等技术特有参数单独配置。
- 模式与算法通过可空枚举或条件属性选择；开关使用 `boolean`，不增加表示未配置的 `none` 枚举值。

## Jackson 日期时间兼容规则

[通用自动配置](SCOPE.md#framework-starter-autoconfigure)在 Spring Boot 标准定制器之后处理 `spring.jackson.date-format` 的字符串格式。应用自行创建的 `ObjectMapper` 不会被这个 builder 定制器改写。未指定格式时保留 Jackson 默认日期处理，指定 `DateFormat` 全限定类名时由 Boot 实例化。

- `Date` 的字符串格式遵循 `SimpleDateFormat`。例如配置 `yyyyMMdd` 和 `Asia/Shanghai` 时，`2024-06-02T16:00:00Z` 输出为 `"20240603"`。未指定时区时使用 Jackson 默认 UTC，与应用注入的 `Clock` 分开。
- 读取时优先完整匹配配置格式。若仅匹配日期前缀，继续按智能格式读取完整时间。智能输入可用 `-` 或 `/` 分隔年月日，日期后可用空格附加小时、时分、时分秒或带一至三位小数秒的时间。其余输入交由 Jackson 标准日期解析器尝试，例如带偏移的 ISO 时间。
- 智能输入和常用的 `ss.SSS` 格式对一至两位小数秒右补零。`12:34:56.1` 与 `12:34:56.100` 表示同一时刻。输出日期或秒级格式会舍弃未包含的字段，不能从文本恢复原始精度。
- Java Time 使用 `DateTimeFormatter`，默认输出格式依次为 `yyyy-MM-dd`、`yyyy-MM-dd HH:mm:ss.SSS`、`HH:mm:ss.SSS`。显式自定义格式优先用于读写，保留智能输入和 Jackson 原生 ISO 输入。字段上的 `@JsonFormat` 可单独指定格式。应用提供对应的序列化器或反序列化器 Bean 时，默认 Bean 退让。

[JacksonDateFormatTest](../framework-starter-autoconfigure/src/test/java/com/cloud/framework/starter/autoconfigure/jackson/JacksonDateFormatTest.java) 通过装配后的 Mapper 验证格式、时区、小数秒和覆盖行为。可在工程根目录运行 `mvn test -pl :framework-starter-autoconfigure -am`。

## 持久化信封模式

领域事件存储和可靠 Outbox 都使用不带数据库技术注解的信封 record。应用负责持久化实体、数据库映射和仓库实现。

- 领域事件存储使用 `DomainEventEnvelopePersistenceRepository`。MapStruct 映射器通过载荷转换器写入 JSON。默认存储通过 `nextLongId` 取号，检查映射结果保留了生成的 ID，整批转换完成后才调用 `saveAll`。
- 可靠 Outbox 使用 `IntegrationEventOutboxRepository`。追加事件需要同时冻结 JSON、指定批次位置并初始化投递状态。这些操作由包内 [OutboxEnvelopeFactory](../framework-starter-outbox/src/main/java/com/cloud/framework/starter/outbox/reliable/OutboxEnvelopeFactory.java) 一次完成。工厂从应用的 `ObjectMapper` 派生并复用专用 `ObjectWriter`，不修改全局配置。状态初始为 `PENDING`，重试次数为零，认领令牌、发布时间、失败时间和失败摘要为空。每批共用同一个创建时间和初始更新时间。
- [JPA 测试适配器](../framework-starter-tests/framework-starter-outbox-jpa-rabbitmq-test/src/test/java/com/cloud/framework/starter/outbox/jpa/rabbitmq/test/persistence/mapstruct/IntegrationEventOutboxJpaMapStructMapper.java) 使用共享 MapStruct 配置在实体与信封之间双向复制字段，保留 JSON 原文和认领令牌。该映射属于数据库适配器。Outbox 生产模块只直接依赖 `framework-kernel`、`framework-message` 和 `framework-ratelimiter` 三个 framework 模块。Spring Context 仍会传递引入 Spring AOP。

## 技术接口校验与错误分类

通用错误按[框架错误归属](../../framework/docs/TECH.md#框架错误归属)分类，能力错误按[跨工程错误码登记](../../framework/docs/TECH.md#跨工程错误码登记)分配。普通技术接口直接执行 `Require` 校验，受管方法沿用接口约束。配置属性的 `@Validated` 用于绑定校验。Spring 的缺 Bean、属性绑定和 HTTP 请求校验异常保留原有类型及字段路径。

| 入口 | 失败分类 |
| --- | --- |
| `AbstractKeyResolver` | 键段数组为 null 使用 `100001`。前缀只读取一次，返回 null 使用 `100002`。可选段的过滤仍由资源名解析器处理 |
| `CosIdLongIdGenerator` | 空白名称使用 `100001`。查找和发号异常原样传播 |
| Redis 锁 | 两个提供器复用 `LockContext` 的键段规则，先校验再归一化。调用参数错误使用 `100001`，无有效物理键或锁使用 `100002` |
| 领域事件存储 | 批次元素无效使用 `100001`，发号为空、映射结果为空或 ID 不符使用 `100002`。写入 JSON 失败使用 `100005`。事件存储局部码 `520–539` 保留，当前无启用项 |
| 审计 | 错误开关、方法声明、字段及表达式使用 `100004`。调用时主体、表达式或快照组件返回值违约使用 `100002`。写入 JSON 失败使用 `100005`，读取快照失败使用 `100006`。不在诊断中附加原始载荷或 Jackson 异常文本 |

Redisson 看门狗与租期冲突使用 `FrameworkException.configurationInvalid`（`100004`），显式诊断包含 `lockWatchdogTimeout` 和 `framework.lock.redis.lease-time`，公开消息为 `FRAMEWORK: Invalid configuration`，MyBatis-Plus 不支持的数据库保留 `PersistenceError.UNSUPPORTED_DATABASE`（`100600`）。消息及 Outbox 分别见 [RabbitMQ 错误分类](#rabbitmq-错误分类)和 [Outbox 错误分类](#outbox-错误分类)。

## 模块适配细节

- `NamespaceAutoConfiguration` 装配 `NamespaceResolver`，并提供委托 `ResourceNameResolver` 的 `AbstractKeyResolver` 基类。
- `CosIdIdGeneratorAutoConfiguration` 只在存在 `IdGeneratorProvider` 时提供 `CosIdLongIdGenerator`。
- 绑定 `framework.lock.redis.lease-time` 时统一校验两种提供者共用的租期，范围从 1 秒到 `Long.MAX_VALUE` 纳秒。直接构造 `RedissonLock` 时若转换溢出，以 `100004` 报告配置项并保留原因。
- Spring Integration 锁通过 `RedisLockRegistry` 与 renewal scheduler 适配；续期线程池和 remove-on-cancel 单独配置。Redisson 使用 watchdog，并通过 `RedissonAutoConfigurationCustomizer` 对齐租期配置。
- 消息 converter 通过 `BeanPostProcessor` 注入 `DefaultMessageHandlerMethodFactory`。
- 分区与延迟拓扑分别使用 registry 和 declarer，由 `RabbitTopologyInitializer` 在单例初始化完成后声明。
- outbox 状态时间使用 `Instant`，通过可注入的 `Clock` 获取；异步执行复用 Boot 的 pool 属性模型并独立配置线程名前缀。
- MyBatis-Plus 的 `InnerInterceptor` Bean 经 `orderedStream()` 加入拦截器链。

## Actuator 方法审计

本节定义 `framework-starter-audit` 与 `framework-starter-audit-actuator` 的实现。基础模块提供注解、终态记录和写入契约。核心 starter 编译注解、拦截调用并组装单条记录；Actuator 适配模块只提供默认仓库写入器。核心按职责分包：`definition` 启动扫描与运行期延迟编译，`resolver` 动作与主体解析 SPI，`invocation` 调用期拦截与 JSON 快照，`failure` 失败处理器；`framework-starter-audit-actuator` 包含 `recorder` Actuator 写入适配与自动配置。[基础审计契约](../../framework/docs/SCOPE.md#framework-audit) · [Starter 职责](SCOPE.md#framework-starter-audit)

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

Starter 扫描审计方法，校验代理入口和受支持的同步返回形态。按可发现的目标类型为每个方法编译一份不可变的 `AuditDefinition`，启动后由各次调用复用。

```java
record AuditDefinition(
        AuditPolicy policy,
        String source,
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

| 属性 | 定义编译规则 | 求值方式 |
| --- | --- | --- |
| `resourceType` | 检查注解中的非空声明，并编译固定值或模板。 | 固定值如 `gateway-config`，动态模板如 `#{#cmd.resourceType}`。调用前求得非空白字符串。 |
| `action` | 优先编译显式声明。留空时调用 `AuditActionResolver`，将解析出的动作标识保存为字面量表达式。补齐失败时报告方法并拒绝启动。 | 与 `resourceType` 使用相同的模板语法。调用前求得非空白字符串。 |
| `correlationId` | 声明时编译普通 SpEL。 | 调用前从具名入参取值，例如 `#cmd.correlationId`。结果应为字符串或标量，标量转字符串；空白省略。 |
| `input` | 校验 `Audit.Field.name` 与 `value`，检查同一映射的键是否重复，再编译取值表达式。 | 调用前从具名入参取值，例如 `#cmd.version`。 |
| `returnFailureWhen` | 显式值优先。留空时采用匹配的 `AuditReturnFailureProfile` 默认条件。 | 正常返回时以原始返回值为根求取布尔值。 |
| `onReturnSuccess` | 校验并编译字段映射。 | 正常返回且判为成功时，以原始返回值为根取值。 |
| `onReturnFailure` | 显式的字段映射整体生效。留空时采用匹配的 `AuditReturnFailureProfile` 默认字段。 | 正常返回且判为失败时，以原始返回值为根取值。 |

HTTP 自动配置提供 `HttpAuditActionResolver`，从 Controller 方法级 HTTP 映射的 `name` 取得动作，例如 `@PostMapping(name = "gateway.draft.publish")`。应用可注册自己的 `AuditActionResolver`。`AuditActionResolver` 与 `AuditPrincipalResolver` 共用基类 `AuditResolver`，统一返回 `String`，`null` 或空白表示无法解析：三参 `resolve(method, targetType, arguments)` 在调用期使用，二参 `resolve(method, targetType)` 为默认方法，编译定义时以 `null` 实参委托三参。扫描时动作解析失败会拒绝启动。调用时主体解析返回空白或延迟编译时动作解析失败，均按准备故障处理。

声明引用具名参数时，Starter 通过 `ParameterNameDiscoverer.getParameterNames(method)` 检查方法参数名是否可用，并校验所引用的名称。Java 方法使用 `-parameters` 保留参数名。各表达式由 Spring 在定义编译时解析，执行时使用只读的 SpEL 求值上下文。

Spring 按 `AuditReturnFailureProfile.getOrder()` 升序注入列表。`AuditDefinitionFactory` 构造时用 `List.copyOf` 固定列表结构和顺序，保留 Profile 实例。编译时选择首个匹配方法的 Bean。自定义规则默认顺序为 0，内置 `BaseResult` 规则为 100。使用方可覆写 `getOrder()` 返回小于或大于 100 的值，分别在内置规则之前或之后匹配。需要确定先后时应避免相同顺序值。全部 Bean 均未匹配时使用 Lambda 常量 `AuditReturnFailureProfile.DEFAULT`，它不注册为 Bean，也不参与排序。

| Profile | 默认 `returnFailureWhen` | 默认 `onReturnFailure` |
| --- | --- | --- |
| `BaseResult`（包括 `Result<T>` 和 `PageResult<T>`） | `!success`，沿用 `isSuccess()` 的判定。 | 以原始返回值 为根，从 `code`、`message` 提取 `errorCode`、`errorMessage`。 |
| 未匹配任何规则 | 空，正常返回默认成功。 | 空映射。 |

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

方法执行前，Starter 调用 `AuditPrincipalResolver.resolve(method, targetType, arguments)` 从可信身份来源取得操作者，并在具名参数上下文中求出 `resourceType`、`action` 和可选的 `correlationId`。`input` 在调用前按声明字段求值并立即序列化，不保存业务对象引用。

方法执行完成后，先检查是否抛出异常，再选择结果分支。

| 执行结果 | `outcome` | `output` |
| --- | --- | --- |
| 抛出异常 | `FAILURE` | 直接进入默认异常规则。审计侧将异常归一为 `BaseException`，读取 `getErrorCode()` 和 `getErrorMessage()`。框架异常沿用这两个字段，其他异常按框架内部错误记录。 |
| 正常返回且 `returnFailureWhen` 为 `true` | `FAILURE` | 以原始返回值为根，执行 `onReturnFailure`。 |
| 正常返回且条件为 `false`，或补齐后仍为空 | `SUCCESS` | 以原始返回值为根，执行 `onReturnSuccess`。 |

记录沿用 `AuditDefinition.policy()`。同一写入器可按 `record.policy()` 隔离尽力写入或让强制写入参与应用的共同提交。默认 Actuator 适配器沿用原事件格式，不向事件数据添加策略字段。方法结束时用 `Clock.instant()` 记录时间。仅对选中的返回分支或归一化错误字段生成 `output` 快照。两份 JSON 对象文本与可选的 `correlationId` 是 `AuditRecord` 的独立属性，写入器可直接保存字符串。即使入参与返回值引用同一容器，两份快照也分别反映各自的提取时点。

`AuditProxyRegistrar` 与事务基础设施共用 Spring 自动代理创建器。Advisor 在创建代理时匹配注解，`AuditInterceptor` 在调用时按目标类和具体方法查询已发布的索引。每次调用独立创建只读 SpEL 上下文，入参和返回值不会缓存到方法定义中。

### 延迟编译与并发注册

当 `@Lazy` 工厂方法或 `FactoryBean` 只能预测接口时，拦截器优先采用具体实现的合并注解。[`AuditDefinitionRegistry`](../framework-starter-audit/src/main/java/com/cloud/framework/starter/audit/definition/AuditDefinitionRegistry.java) 将工厂、按目标类型和具体方法建立的两级并发索引、正在编译的方法放在同一个注册版本中。注册时先复制两级索引，再用一次 `volatile` 赋值发布。复制失败保留原版本。并发注册以最后一次发布为准。已经开始的解析允许返回原版本的结果，也只会写入原版本。仅传入索引的公开 `register` 不继承旧工厂。

`get` 只查询已经发布的定义，未命中立即返回空。拦截器随后调用 `resolve`。同一版本中的执行权按目标类型与具体方法区分，接口方法与实现方法映射到同一具体方法，共用父类方法的不同目标类型分别处理。

1. 首次未命中时通过 `putIfAbsent` 登记本轮的 `CompletableFuture<AuditDefinition>`。获得执行权后复查定义，避免与刚完成的编译重复。
2. 在并发映射的原子更新回调之外调用工厂，包括动作解析、返回规则匹配及表达式编译。成功后只写入对应方法。即使重载方法哈希相同，编译也可以并行。
3. 编译结束后按键和任务身份移除本轮登记，再将成功定义或故障交给持有本轮 Future 的调用。等待者只读取本轮结果，不重新争抢编译权。失败不写入索引。移除登记后到达的调用可以立即重试，即使上一轮等待者尚未返回，两轮结果也相互隔离。
4. 失败时显式包装一层 `CompletionException`，等待者只解开这一层，保留原始运行时异常或 `Error` 实例，包括解析器本身抛出的 `CompletionException`。自定义诊断处理器应将共享的异常视为只读。每个请求仍独立处理准备故障。尽力审计继续执行业务，强制审计逐次报告并阻断，原始 `Error` 按原语义传播。

共享范围以获取同一编译任务为准。快速连续失败仍可能触发多轮编译，没有失败缓存或重试冷却期。运行中替换注册版本时，旧版本失败不会删除新版本的任务或覆盖新定义。

同步审计的同键首次调用可能等待编译完成，没有独立等待超时。解析器和规则应快速、线程安全且不依赖审计调用完成。当前线程已在本注册表内编译时，如果嵌套解析需要等待其他编译，将抛出 `FrameworkException`，避免自等和交叉等待。最外层在退出时清除线程标记。不同版本间不等待。启动能发现的非法声明仍阻止启动。

[注册表并发测试](../framework-starter-audit/src/test/java/com/cloud/framework/starter/audit/definition/AuditDefinitionRegistryTest.java) 覆盖同键首次编译、重载与继承方法、注册替换、同轮异常共享、后续重试和递归保护。[代理验证](../framework-starter-tests/framework-starter-audit-actuator-test/docs/AuditResolutionIT.md)覆盖两种代理和审计策略下的逐次诊断、业务执行及恢复写入。性能对比应分别测试常规 `get` 命中、直接 `resolve` 命中、同键及不同键首次解析。持续故障场景按批次并发访问同一未缓存方法，记录编译次数、吞吐和延迟分位数，并确认每个调用都收到预期故障。快速同键首次调用需要额外的协调成本，不能用不同方法并行编译的收益推断每次审计的性能。

在扫描完成前进入拦截器，或延迟编译失败时，按 BEFORE_INVOKE 诊断并执行已知策略。不能识别声明时按 REQUIRED 阻止调用。应用应在启动完成后再开放入口。关闭审计时没有拦截器，无法对启动扫描看不到的具体实现提供运行期保护。详见[代理与定义解析验证](../framework-starter-tests/framework-starter-audit-actuator-test/docs/AuditResolutionIT.md)。

`JacksonAuditSnapshotter` 在初始化时复制应用的 `ObjectMapper`，保留应用的时间等序列化模块，关闭默认类型信息和根包装，保留已声明字段的 null 值。复用 `ObjectWriter` 一次序列化整组字段，无字段直接返回 `{}`。容器嵌套上限为 16 层（含根对象）。循环引用、超限及不可序列化的值按提取阶段报告失败。自定义 `AuditSnapshotter` 也须生成独立的 JSON 对象文本，必须保证语法合法且只有一个根对象。核心在提取点拒绝 null、空白和去除首尾空白后不以左右花括号包围的值，不重新反序列化。形如 `{bad}` 的非法内容须由实现方拒绝。

审计不提供脱敏或遮蔽规则。`principal`、`resourceType`、`action`、`correlationId`、字段值、嵌套映射键、返回结果和异常公开消息均按原样写入，空白关联标识在记录中为 null，Actuator 省略该键。需要留存的敏感数据应在声明前完成处理，或改用稳定的非敏感标识；禁止把完整请求或响应作为字段传入。

### 写入时从 AuditRecord 转换 AuditEvent

Actuator 写入适配器实现 `AuditRecorder`。它接收终态记录，转换为 Actuator `AuditEvent`，并同步交给 `AuditEventRepository` 写入。

| `AuditEvent` 属性 | 组装规则 |
| --- | --- |
| `timestamp` | 取 `AuditRecord.getTimestamp()`，重放时沿用原记录的时间。 |
| `principal` | 取 `AuditRecord.getPrincipal()`。 |
| `type` | 拼接 `resourceType.action.outcome`，其中终态值为 `SUCCESS` 或 `FAILURE`。 |
| `data` | `ObjectReader` 将两个 JSON 对象还原为 `input`、`output` 映射。非空白关联标识放在同级 `correlationId`。 |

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

Actuator 适配器通过 `Require` 校验外部记录。记录、`policy`、`timestamp`、`outcome` 必须非 null，`principal`、`resourceType`、`action` 必须非空白。元数据错误在解析前以 `100001` 拒绝，`correlationId` 为 null 或空白时省略。强制审计拦截器仍按策略处理写入失败（`100540`）。读取快照时要求根节点为 JSON 对象（解析失败为 `100006`）。完整解析复用独立的读取配置，禁用默认多态类型，浮点数使用 `BigDecimal`，数组和对象按通用容器还原。无效 JSON、非对象根节点或多余根节点均使本次写入失败。两份快照都解析成功后，默认写入器直接调用 `AuditEventRepository.add`，不再发布 Spring 审计事件。应用显式组合两个审计模块，核心通过 `AuditRecorder<AuditRecord>` 注入写入器，两者无需指定自动配置先后顺序。

Actuator 写入器的 `@ConditionalOnMissingBean` 从工厂方法返回类型推断完整的 `AuditRecorder<AuditRecord>`。专用子类型写入器可共存，仅注册专用写入器时仍需为默认写入器提供仓库与 ObjectMapper。

### 审计故障处理与限频

启动时缓存注解策略和方法签名。接入时检查既有声明，默认尽力策略会在主体或动态动作提取失败时继续业务。需要强制传播的入口显式声明 `@Audit(policy = AuditPolicy.REQUIRED, resourceType = "config", action = "publish")`，并先验证应用保障条件。启用审计时，扫描发现声明非法或缺少必需 Bean 会导致启动失败。

核心 starter 仅在 [自动配置清单](../framework-starter-audit/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports) 中注册 [AuditAutoConfiguration](../framework-starter-audit/src/main/java/com/cloud/framework/starter/audit/AuditAutoConfiguration.java)。核心和 Actuator 的外层入口均显式关闭延迟初始化，通过 `EnvironmentAware` 独立校验 `framework.audit.enabled` 原始字符串，防止非法值跳过全部分支。内部配置通过 `@ConditionalOnProperty` 选择分支，Actuator 仅在启用时加载依赖 Jackson 的写入器配置。

- `true` 选择 `AuditEnabledConfiguration`，注册代理创建器、方法 Advisor 和拦截器，并执行完整扫描。写入器由应用或适配模块提供。
- 未配置或 `false` 选择 `AuditDisabledConfiguration`，仅注册 `requiredAuditDeclarationCheck`，复用目标类型扫描检查强制声明，不安装审计代理。
- 其他值导致启动失败。Actuator 适配器独立校验同一开关，不依赖核心配置入口。

目标类型解析失败时，启用扫描拒绝已知的任意审计声明，关闭检查只拒绝已知的强制声明。无核心 starter、显式排除自动配置、手工创建的对象、自调用及不可预测的目标类型不受此检查保障。

| 阶段 | 故障范围 | BEST_EFFORT（默认） | REQUIRED |
| --- | --- | --- | --- |
| BEFORE_INVOKE | 定义解析、主体、资源、动作、关联标识及入参快照 | 跳过本次审计，业务执行一次 | 抛出审计异常，方法不执行 |
| AFTER_INVOKE | 返回分类、出参快照及记录构造 | 保留调用结果 | 向应用报告失败 |
| WRITE | 写入器解析或写入确认 | 保留调用结果 | 向应用报告失败 |

`AuditInterceptor` 在审计失败时调用 `AuditFailureHandler`。拦截器持有独立的 `AuditFailureFallback`，由它调用处理器的 `handle`。处理器抛出运行时异常时按策略、阶段、来源、原故障和处理器异常类型聚合。首条同步输出 ERROR，随后按 60 秒窗口合并。首次故障启动独立定时器，每秒检查到期计数，无后续请求也会汇总并释放空闲分类。窗口清空后停止调度，拦截器关闭时清算剩余计数。兼容入口 `AuditFailureHandler.report` 使用单独的共享窗口，空闲后也会停止调度。兜底不重入处理器、指标或日志执行器。日志后端自身失败时终止诊断。

强制审计将普通审计故障包装为带阶段及原因的 `FrameworkException`。审计能力使用 FRAMEWORK 前缀 100、局部码 540，见 [AuditError](../framework-starter-audit/src/main/java/com/cloud/framework/starter/audit/failure/AuditError.java)。按 `AuditError.REQUIRED_AUDIT_FAILED.errorCode()` 识别直接或附加的技术异常，不解析消息。业务已抛异常时保留原异常对象，通过 `getSuppressed()` 读取附加故障。若原异常与审计失败是同一实例，诊断仍接收原始故障，附加的 `100540` 保留阶段且 cause 为空，避免异常链形成环。原异常禁用抑制时仍会调用诊断处理器。诊断不能代替提交决策。应用若允许特定业务异常提交，必须验证同时写入失败时仍能阻止提交。无法可靠获得附加异常时，应在相关异常路径统一回滚或使用独立的一致性保障。正常返回 `Result.failure()` 只决定审计终态，是否提交由应用决定。审计组件的 `Error` 不降级。

应用必须在真实调用入口确认原子性保障并处理失败，包括业务层捕获异常及操作结果不确定的路径。框架不启动事务、不调整事务顺序、不重放业务。应用可以选择同一事务资源或其他原子机制。需要对回滚操作单独留痕时，应另行提供可靠记录通道。尽力审计写入须限制阻塞时间，避免写入失败将业务事务标记为回滚。详见[真实代理和数据库示例](../framework-starter-tests/framework-starter-audit-actuator-test/docs/AuditAtomicityIT.md)。

#### 审计故障窗口的并发与容量

默认处理器按策略、阶段、来源和错误分类聚合。准备或构造失败用实际方法签名，写入失败用写入器类型，错误分类用框架错误码或异常类型。保留 32 个常规桶，超限后每个策略与阶段组合最多一个 other 桶。首条立即提交，随后按 60 秒单调时钟窗口合并次数。首次故障启动定时器，此后每秒检查到期计数，无后续请求也会汇总。刷新抛出运行时异常时继续后续刷新，另用独立窗口按异常分类汇总 ERROR，标记 FLUSH、FLUSH_FAILED、次数和窗口时长。关闭时一并清算。空闲桶到期释放。关闭时停止定时器，同步输出尚未领取的排队摘要和窗口余数。已领取任务由执行器完成。尽力降级记 WARN，强制阻断或故障报告记 ERROR，日志不推断业务是否已回滚。

`auditFailureTaskExecutor` 默认单线程、队列 1024。通过 `@Bean(defaultCandidate = false)` 和按名称限定的 `@Qualifier` 隔离诊断执行器，保留 Boot 默认应用线程池以及无指定执行器的 `@Async` 选择行为。同名执行器可替换默认实现，自定义处理器使默认处理器及其执行器一并退让。详见[自动装配验证](../framework-starter-tests/framework-starter-audit-actuator-test/docs/AuditAutoConfigurationIT.md)。

[AuditFailureWindow](../framework-starter-audit/src/main/java/com/cloud/framework/starter/audit/failure/AuditFailureWindow.java) 由默认处理器、处理器异常兜底和刷新异常兜底各自持有。它支持到期提取、拒绝归还及关闭清算，不能直接用仅在记录时轮换的 `IntervalCounter` 替代。

- 容量按实例管理。新增常规分类在 `ConcurrentHashMap.compute` 内复查同键状态，用 `Semaphore.tryAcquire()` 非阻塞预留名额。满额时退出本键更新，再访问同一策略与阶段的 `other` 桶。普通审计的两种策略与三个阶段最多对应六个溢出桶。刷新异常使用独立窗口，溢出时也保持刷新分类。归还溢出摘要不会占用常规名额。
- `slots` 控制常规名额，`published` 仅用于判断能否直接向溢出桶累加。新增常规桶在同键更新返回后才增加发布计数。回收时先减少发布计数，再归还名额。最后一个名额仍在登记时，未命中的请求必须复查原键。
- 未命中原键时，先查对应的 `other` 桶，再确认 32 个常规名额已发布且原键仍不存在。未到期、未封存且累加成功时，默认处理器与降级处理器都无需取得生命周期锁。其余情况回到锁内复查。常规名额恢复后重新按原键登记，原有汇总不拆分。仅复用策略与阶段组合及刷新故障的固定溢出键，不缓存超限来源。
- 活跃分类先用单槽原子累加。并发创建或单槽竞争时，在同键更新内封存旧槽并将余数移入同起点的 16 槽计数数组。按线程 ID 低位选择槽位，相邻槽相距 128 字节，扩展后每桶约 2 KiB 数组数据。下个窗口重新从单槽开始。按键更新仍可能受到哈希碰撞影响，持续竞争时 CAS 可能重试。
- 请求与定时刷新在同键更新内复查到期条件。先轮换的一方逐槽交换为封存标记并领取次数，迟到的写入重查当前桶。请求触发时包含本次故障。刷新只提取已有计数，空闲桶到期后删除，遍历结束再归还已删除的常规槽位。回收完成前的新分类可能暂时进入溢出桶。
- 拒绝归还只累加次数，不触发输出。原桶已回收时按当前容量重新归类并从归还时刻起算。计数器按正整数累加，槽内和汇总时都在 `Long.MAX_VALUE` 饱和。时长使用单调时钟差值，不依赖系统日期。
- 窗口本身不调度任务、不输出日志、不调用指标后端。定时遍历按键处理，不提供全局时间点快照。两个处理器对未到期分类直接尝试原子累加，成功时无需取得生命周期锁。关闭时先停止接收，再封存各槽。封存前成功的累加计入本次清算，封存后失败的写入在锁内复查关闭状态，不能重建已关闭的桶。

[窗口测试](../framework-starter-audit/src/test/java/com/cloud/framework/starter/audit/failure/AuditFailureWindowTest.java) 覆盖最后一个槽位竞争、多轮回收、策略与阶段隔离、单调时钟回绕、请求与定时刷新同时到期、批量归还及并发计数守恒。[诊断集成测试](../framework-starter-tests/framework-starter-audit-actuator-test/docs/AuditDiagnosticsIT.md) 验证执行器拒绝、关闭清算及日志后端异常隔离。

#### 诊断任务归属与定时器生命周期

[默认处理器](../framework-starter-audit/src/main/java/com/cloud/framework/starter/audit/failure/DefaultAuditFailureHandler.java)在待领取任务集合的短临界区内处理首次记录、竞争后的复查和窗口轮换。定时刷新先登记整批摘要，再逐一提交。工作线程、拒绝处理和关闭流程通过移除同一任务竞争归属，只有领取成功的一方能输出或归还次数。即使执行器同步运行后抛错、延迟拒绝或重复调用任务，也不会再次归还或打印。关闭不等待阻塞中的提交或已领取的输出。执行器调用、日志、指标和调度器启停都在临界区外，调用方仍可能被自定义执行器阻塞。

默认处理器用原子标记协调首次调度，启动失败按刷新故障报告，后续记录可重试。启动成功后定时器保留到关闭。[降级处理器](../framework-starter-audit/src/main/java/com/cloud/framework/starter/audit/failure/AuditFailureFallback.java)用窗口锁协调启动资格、定时器归属和清算。在锁外创建并调度，重新持锁确认窗口仍活跃且未关闭后才登记，未登记的定时器立即停用。最后一个空闲桶回收时解除登记，迟到的旧回调不能操作新窗口。启动失败时仍可由请求或关闭触发汇总，下次记录重试。单次刷新异常不会终止后续轮次。已提取的降级摘要由提取线程同步输出，关闭只清算剩余计数。

默认处理器的异步任务和关闭清算使用同一输出逻辑。与降级处理器一样，每条摘要单独捕获日志后端的 `RuntimeException`，不向同一诊断通道再次报告，不归还已领取的次数，也不计作执行器拒绝。关闭主定时器失败时仍尝试关闭降级处理器，两个处理器均在定时器关闭后尝试输出已提取的摘要。资源关闭异常在清算后向调用方传播。该隔离仅作用于诊断日志，不改变审计写入确认和强制审计故障传播。

默认处理器只提交不可变摘要，不保留异常引用。处理器最多跟踪 1024 个未领取任务，达到上限或执行器拒绝提交时将次数归还窗口，等待下次汇总。可选 `MeterRegistry` 逐次统计 `framework.audit.failures`，标签为 `policy`（best_effort、required）和 `stage`（before_invoke、after_invoke、write）。强制准备失败另计 `framework.audit.blocked`。指标 `framework.audit.failures.dropped` 统计因满额或拒绝而实际归还的摘要任务数。自定义处理器负责等效诊断，任何日志限频都不跳过逐次审计写入。

#### 审计并发性能复验

使用 JDK 17，在工程根目录执行。先按[基础限频复验](../../framework/docs/TECH.md#限频性能复验)安装同版本 framework，使用相同的 Maven 本地仓库。[审计基准](../framework-starter-audit/src/test/java/com/cloud/framework/starter/audit/failure/AuditBenchmark.java)仅在测试源码中编译，不随常规测试执行，不进入交付 JAR。

```bash
mvn -pl framework-starter-audit -am test-compile
mvn -f framework-starter-audit/pom.xml dependency:build-classpath -Dmdep.outputFile=target/probe.cp -DincludeScope=test
cd framework-starter-audit
java -Xms384m -Xmx384m -cp "target/test-classes:target/classes:$(cat target/probe.cp)" com.cloud.framework.starter.audit.failure.AuditBenchmark > target/audit.csv
```

固定审计策略和阶段，预填 1、32、256 个来源，分别覆盖单键、常规分类满额和超限聚合。默认处理器同步执行已领取的任务，冻结时间，按首条提交数与最终窗口余数核对总量。降级路径注入持续失败的诊断处理器，通过接收端核对首次输出和关闭清算。拒绝场景每 128 次申请推进一分钟，拒绝全部提交，验证次数全部归还。[编译失败场景](../framework-starter-audit/src/test/java/com/cloud/framework/starter/audit/definition/CompilationProbe.java)检查同一方法持续失败时原异常传播与后续重试。真实日志次数、拒绝先于关闭和关闭先于拒绝的归属由 [AuditDiagnosticsIT](../framework-starter-tests/framework-starter-audit-actuator-test/docs/AuditDiagnosticsIT.md) 单独检查。

各场景用 1、8、32 个线程，预热两轮、记录五轮，每轮 65,536 次，按线程每 127 次采样一次。先验证退出码为零且有 120 行数据。固定机器、JDK、堆大小和日志配置，分别比较五轮吞吐（百万次/秒）、P50 和 P99（纳秒）、工作线程分配量（字节/次，不可用为 -1）的中位数。`observed` 分别为默认和拒绝路径的执行器提交次数、降级路径清算后的输出总次数（均含预填）或实际编译次数。计时不含预填和关闭清算，不测量生产日志 I/O。测试类路径未绑定日志实现时 SLF4J 会提示使用 NOP。普通回归不设置吞吐门槛。

#### Web 异常日志采样

两个 Web 模块直接依赖 `framework-ratelimiter`。每个默认处理器持有两个[本地最小间隔限频器](../../framework/docs/TECH.md#本地限频)。技术异常（包括强制审计技术故障）使用 WARN，服务端校验异常和未知异常使用 ERROR。两者分别以不可变的 `FailureKey` 组合响应错误码和异常类全名。未知异常的日志键复用从 `FrameworkError.INTERNAL_ERROR` 取得的固定错误码 `100000`，同类型的不同消息和原因链共享间隔。每级最多 64 个有效组合，每实例合计最多 128 个。首次放行后至少间隔 60 秒，拒绝不延长间隔，满额时跳过该级别的新组合。日志条数不能用于统计请求失败总量。

两级均使用 [framework 的小容量快照路径](../../framework/docs/TECH.md#并发放行与容量回收)。到期后并发申请通过 CAS 一次提交清理和放行，发生竞争时重新判断。只在取得许可后调用日志后端，仅捕获该次 WARN 或 ERROR 调用抛出的 `RuntimeException`。失败不重试、不退还许可、不递归记录，因此窗口内可能没有成功输出。限频判断和响应转换不在捕获范围内，`Error` 继续传播。HTTP 500 仍逐次返回对应的标准错误码、消息和空数据。

MVC 和 WebFlux 可以独立引入，两个模块分别保留采样间隔、容量和键类型，避免引入另一套 Web 技术栈，也避免让通用限频模块承担 Controller 日志策略。两侧的默认值作为一份公开契约维护，变更时须同时核对两个处理器和共用的行为测试。放行时可能复制最多 64 项的快照，CAS 竞争会增加重试和分配。扩大容量前需重新评估执行线程和限频路径。限频器只决定是否尝试输出 WARN 或 ERROR，WebFlux 的日志调用仍在当前线程执行。部署时应检查日志后端的非阻塞配置和满载策略，避免在事件循环等待队列空间或同步写入文件、网络。

详见[日志采样并发与容量验证](../framework-starter-tests/framework-starter-logging-test/docs/StarterLoggingIT.md)和[审计诊断集成验证](../framework-starter-tests/framework-starter-audit-actuator-test/docs/AuditDiagnosticsIT.md)。

写入器在仓库确认后返回。装配应保证同一条审计事件只有一个仓库写入方。Gateway 快照审计的归档、补写和去重由其持久化适配器负责。[Gateway 管理审计](../../gateway/docs/TECH.md#管理-http-审计)

### 消费方迁移

**Gateway 等旧调用方的升级顺序**

1. 配套升级 framework 与 starter 的依赖管理。主体解析器改用 `com.cloud.framework.starter.audit.resolver.AuditPrincipalResolver` 的 `resolve(method, targetType, arguments)`，从认证上下文取稳定主体；需要时可在确认来源可信后从入参基类回退。保留 `-parameters`。
2. 旧 `inputPayload` 改为 `input`，具名参数以 `#` 引用。旧 `outputPayload` 按终态拆分。对于 `Result<T>` 成功返回，从 `data` 读取字段，失败沿用公开错误码和消息。以同步管理发布方法为例：

```java
@Audit(resourceType = "INGRESS_DRAFT", action = "gateway.draft.publish",
        input = @Audit.Field(name = "revision", value = "#request.expectedSourceRevision"),
        onReturnSuccess = {
                @Audit.Field(name = "outcome", value = "data.outcome"),
                @Audit.Field(name = "snapshotVersion", value = "data.snapshotVersion")})
```

3. 自定义 `AuditRecord` 改为实现策略、关联标识及两份快照的 getter，旧载荷 getter 已删除。`AuditDefinition` 构造参数包含策略和来源，`AuditFailure` 增加同名组件，仍保留双参数构造器。已移除 `AuditValueHasher`。依赖旧公共结构的扩展须同步更新并重新编译。默认尽力审计在主体解析失败时仍执行业务，认证和授权须独立完成。
4. 方法审计写入器使用 `AuditRecorder<AuditRecord>`。原先接收 Actuator `AuditEvent` 的安全及快照审计通道应保留独立适配器或直接使用 `AuditEventRepository`，不要强制转型或让两个写入方重复记录。响应式入口仍应在响应完成边界处理。
5. 新旧注解无法通过替换 JAR 自动迁移。切换前在消费工程验证编译、认证主体、成功与失败返回、异常、主库未确认及回滚。回退时同时回退契约和消费方。starter 测试只验证迁移后的代表性声明。

## RabbitMQ 监听方法参数转换

普通和分区监听器都使用[监听方法工厂](../framework-starter-message-rabbitmq/src/main/java/com/cloud/framework/starter/message/rabbitmq/internal/RabbitHandlerMethodFactory.java)。Spring Rabbit 的载荷解析器读取 AMQP 方法工厂自己的转换器字段，初始化前必须显式设置。优先使用限定名为 `defaultMessageConverter` 的 Spring Messaging 转换器。缺省时使用 `GenericMessageConverter`，可唯一解析的 `ConversionService` 同时用于方法工厂和基础转换器。该转换器仅在工厂内使用，不注册全局 Bean。普通监听器仍使用 registrar 的校验器和自定义参数解析器。见[参数转换测试](../framework-starter-message-rabbitmq/src/test/java/com/cloud/framework/starter/message/rabbitmq/RabbitMessageAutoConfigurationTest.java)。

## 分区监听器注册

[拓扑初始化器](../framework-starter-message-rabbitmq/src/main/java/com/cloud/framework/starter/message/rabbitmq/topology/RabbitTopologyInitializer.java)用于分区和延迟拓扑。它和分区监听器的启动注册各自使用一个[初始化任务](../framework-starter-message-rabbitmq/src/main/java/com/cloud/framework/starter/message/rabbitmq/internal/RabbitInitialization.java)。同一轮调用共享结果，成功后不重复执行。等待者被中断时恢复中断标记，保留中断原因并以 `100002` 退出，不取消执行者。执行者递归进入同一任务时立即以 `100002` 失败。初始化动作抛出的运行时异常和 Error 原样传播。调用方须配置 Broker 访问超时，初始化任务不提供独立超时。拓扑声明失败后下次调用重新声明，已存在的交换机、队列及绑定应允许同参数重复声明。目的地集合为空时不占用初始化任务。执行者复制目的地集合，先按 `RabbitTopologyRegistry.requireDestination` 检查全部元素，再调用 `initialize` 和 `declare`，避免自定义注册表末项无效时已部分声明。配置绑定保留 Bean Validation。`RabbitTopologyDeclarer` 是普通技术接口，两种内置实现直接调用时也通过 `Require` 检查目的地，不依赖代理。见[拓扑初始化测试](../framework-starter-message-rabbitmq/src/test/java/com/cloud/framework/starter/message/rabbitmq/topology/RabbitTopologyInitializerTest.java)。

[分区监听器后处理器](../framework-starter-message-rabbitmq/src/main/java/com/cloud/framework/starter/message/rabbitmq/partitioned/listener/PartitionedRabbitListenerAnnotationBeanPostProcessor.java)在拓扑初始化后切换注册方式。仅靠并发映射和独立的可见性标记，无法保证遍历期间新增的目的地被处理。后处理器以实例内的元数据表为锁，在同一临界区内复制启动列表并切换到即时注册。发现监听器时也在该锁内按目的地去重并确定归属。

- 切换前登记的目的地由启动线程按快照注册。切换后首次登记的目的地由发现线程注册。两条路径都在锁外查询分区、解析 Bean、记录警告和调用 Spring 注册表。消息消费不经过此锁。
- 方法工厂按需创建。并发首次使用可能构造多个候选，只有完整初始化后通过原子交换发布的一个实例会被使用。Spring 的 `RabbitListenerEndpointRegistry` 负责容器登记的互斥，starter 不再额外持锁调用容器工厂。
- 启动快照由同一轮初始化任务处理。每个目的地仅在一个分区注册返回成功后推进下标。再次调用启动回调时从失败分区继续，普通 Spring 启动失败仍会终止当前上下文。
- 即时注册按本次 Bean 创建收集新端点。发生失败时，先清理失败端点，再逆序清理本轮已成功的端点并释放对应目的地。Spring 可能在启动前将容器加入注册表，清理时核对工厂实际创建的容器身份，避免删除预先存在的同名端点。自定义代码不应并发替换框架管理的端点。
- 清理依次尝试移除登记、停止容器和销毁可释放资源。清理异常附加到原异常。清理本身失败时应检查是否残留容器，再决定是否重建上下文。该机制不提供跨分区事务。
- [并发注册测试](../framework-starter-message-rabbitmq/src/test/java/com/cloud/framework/starter/message/rabbitmq/partitioned/listener/PartitionedRabbitListenerAnnotationBeanPostProcessorTest.java)暂停首个端点的登记，同时创建另一目的地的监听器并重复声明，核对两个分区各注册一次。另使用 Spring 注册表验证启动失败续注册、延迟 Bean 重建和同名端点保护。真实 RabbitMQ 消费验证见[分区投递测试](../framework-starter-tests/framework-starter-outbox-rabbitmq-test/README.md)。注册失败仍向调用方传播，未提供多分区注册的原子回滚。

## RabbitMQ 投递与批量发送

[发送模板校验检查](../framework-starter-message-rabbitmq/src/main/java/com/cloud/framework/starter/message/rabbitmq/internal/RabbitTemplateValidation.java)在 Spring 完成模板初始化时核对方法校验拦截器和校验组。仅对已创建的 `PartitionedRabbitTemplate` 和 `DelayedRabbitTemplate` 生效，替换实现也要满足契约。检查使用校验器验证空参数，不实际调用模板、提取函数或中间件，不提前解析懒加载模板。启动所需模板的检查失败会中止启动，按需获取分区模板时失败会向调用方传播。

`PartitionedRabbitProperties` 的 `@Validated` 用于配置绑定，分区数与权重查询由实现显式检查目的地。确认组件 `RabbitPublisherConfirm` 直接校验回调，不依赖代理。配置绑定异常保留原始属性路径。

零延迟消息直接发往 Direct Exchange `delayed.immediate.x`，按完整目的地精确匹配。正延迟消息仍从最高层进入，保留二进制前缀，最终由 Topic Exchange `delayed.delivery.x` 按层数对应的通配符和目的地匹配。两种路径共用业务队列。三层时，立即发送到 `1.1.1.orders` 与延迟七个 tick 发送到 `orders` 的路由键相同，但进入不同交换机。参见[真实 RabbitMQ 隔离验证](../framework-starter-tests/framework-starter-message-rabbitmq-delayed-test/docs/BinaryDelayedRabbitMqIT.md#同名路由键隔离)。

同一 vhost 的共享层级须使用一致的层数和 tick。自动声明不会删除已有持久绑定。复用旧测试环境时，先停用旧发送端，核对并移除 `delayed.delivery.x` 上旧的原始目的地绑定，保留带层级通配符的绑定，或使用干净的 vhost。否则正延迟消息仍可能命中遗留绑定。

`tick-duration` 必须是至少 1 毫秒的整数毫秒值。发送端按请求延迟向上取整计算 tick 数，最大为 `2^levels - 1`。队列第 i 层的 TTL 为 tick 毫秒数乘以 `2^i`，启动时校验最高层乘积不溢出。

[分区模板](../framework-starter-message-rabbitmq/src/main/java/com/cloud/framework/starter/message/rabbitmq/partitioned/template/AbstractPartitionedRabbitTemplate.java) 的单条与批量入口共用准备逻辑。每个输入位置的 `payloadSupplier`、`headersSupplier` 和 `partitionArgSupplier` 分别接收原始来源，每次尝试各调用至多一次。来源、正文和分区参数必须非空，消息头结果为 null 表示没有自定义头。分区头以解析后的分区键为准。

分区和延迟模板使用 `@Validated`。容器代理执行 `PartitionedOperations`、`DelayedOperations` 及 RabbitMQ 原生发送接口的约束，默认抛出 `ConstraintViolationException`。普通批量正文同时约束容器和每个元素，不级联业务字段。延迟提取结果必须非空、非负且在可支持的范围内。目的地是否已配置、提取的正文是否非空、分区键能否解析及二进制内容属性是否合法，仍由模板及其辅助类在准备阶段检查。每个 `PreparedSend` 保存已计算的路由和已转换的 AMQP 消息，发送时无需再次调用提取函数。

普通对象和字符串通过 `RabbitTemplate.getMessageConverter()` 转换一次。字节数组复制后直接构造消息，不推断 JSON。传入 AMQP `Message` 时复制消息，避免复用同一来源时相互覆盖头。批量入口在打开通道前按输入顺序准备全部路由和 AMQP 消息，准备失败时不发送。发送时在同一通道按序提交，各条使用独立的确认对象。调用方应按整批正文总字节数和消息数量控制内存占用。见[分区准备测试](../framework-starter-message-rabbitmq/src/test/java/com/cloud/framework/starter/message/rabbitmq/partitioned/template/AbstractPartitionedRabbitTemplateTest.java)。

仅对 `byte[]` 正文，[消息头映射](../framework-starter-message-rabbitmq/src/main/java/com/cloud/framework/starter/message/rabbitmq/partitioned/support/PartitionedRabbitMessageSupport.java)将 `content-type` 和 `content-encoding` 分别写入 AMQP 的 `contentType` 和 `contentEncoding` 属性，不在自定义头中重复发送，也不修改来源 Map。两者可独立省略，默认内容类型为 `application/octet-stream`，编码未设置。显式值须为非空白字符串，UTF-8 长度不超过 255 字节。声明只描述现有字节，不触发转码或压缩。任一声明无效时整批拒发。

延迟模板仍预先保存载荷引用、路由和带 Header 浅快照的处理器，在通道内逐条转换、发送并等待批量确认。两个模板均要求调用方保持来源及 Header 可变值稳定。

## Outbox 与分区发布

### Outbox 模式装配

[自动配置入口](../framework-starter-outbox/src/main/java/com/cloud/framework/starter/outbox/IntegrationEventOutboxAutoConfiguration.java) 绑定 `framework.outbox.integration-event` 属性。`mode` 只接受 `direct` 和 `reliable`，忽略大小写，省略时使用 `direct`。空值和拼写错误会导致启动失败。每个模式集中装配自己的发布能力。

- [直接模式](../framework-starter-outbox/src/main/java/com/cloud/framework/starter/outbox/direct/DirectIntegrationEventOutboxConfiguration.java) 优先使用应用的 `IntegrationEventPublisher`。缺省时按 `PartitionedOperations` 创建分区发布器，缺少分区端口时使用联调日志发布器。此模式无需 Jackson、Spring TX、Spring Retry、仓库、时钟和指标后端。
- [可靠模式](../framework-starter-outbox/src/main/java/com/cloud/framework/starter/outbox/reliable/ReliableIntegrationEventOutboxConfiguration.java) 的追加入口需要仓库、时钟和 `ObjectMapper`，发送端口为支持单条确认的 `PartitionedOperations`。可通过应用的 Jackson 配置定制业务字段，须满足[事件身份校验](#事件身份校验)。可靠模式按需装配指标，执行器和重试策略可按 Bean 名称覆盖。应用负责调度补偿。

可靠模式以 `@Bean(defaultCandidate = false)` 注册专用线程池，信号监听器通过 `@Qualifier("integrationEventOutboxTaskExecutor")` 注入。按名称检查覆盖条件，应用自定义普通执行器时仍保留专用线程池。参见[自动装配回归](../framework-starter-outbox/src/test/java/com/cloud/framework/starter/outbox/IntegrationEventOutboxAutoConfigurationTest.java)。

### Outbox 方法校验保护

两种模式复用 Spring 的 `Validator` 和 `MethodValidationPostProcessor`，不重复注册处理器。通过构造器注入公开端口。Direct、Reliable 两个追加实现及 Noop、分区两个对象发布实现均声明 `@Validated`。参数约束和级联标记沿用 framework 接口定义。配置绑定成功本身无法证明方法校验已生效。

[启动检查](../framework-starter-outbox/src/main/java/com/cloud/framework/starter/outbox/OutboxMethodValidation.java)在单例初始化完成时检查选中的 `IntegrationEventOutbox.appendAll`，direct 模式另检查 `IntegrationEventPublisher.publish` 和 `publishAll`。两种模式装配默认分区发布器时，还检查实际注入的 `PartitionedOperations` 上单发、批发各三个重载，包含接口默认方法。direct 未提供发送端口时仍选 Noop，自定义发布器接管时不主动解析发送端口。reliable 默认发布器保持非懒加载。检查不发送事件、不写库、不增加忽略计数。

- 检查 Spring AOP 代理中适用于目标方法的 `MethodValidationInterceptor`。普通事务代理或仅靠运行时参数匹配的切点不足以通过检查。支持可检查的单例 JDK 和类代理，类代理不能拦截的 final 方法会被拒绝。仅提供手工校验、隐藏代理链或使用动态目标的替换实现无法通过这项检查。
- RabbitMQ 和 Outbox 各自检查 `Validator` 和 `MethodValidationPostProcessor`，保持两个 starter 可独立消费。按每个重载的参数数量构造全 null 参数，使用目标方法的有效校验组检查是否触发约束。该检查不调用业务方法。自定义校验处理器应使用与容器一致的校验配置。应用仍须通过真实注入的端口验证嵌套约束及副作用。
- [装配测试](../framework-starter-outbox/src/test/java/com/cloud/framework/starter/outbox/OutboxMethodValidationTest.java)使用末项扩展属性 `tenantId` 无效、嵌套 `payload.number` 无效及聚合类型不一致的批次，核对约束路径、发布调用次数及仓库交互。[批次校验测试](../framework-starter-outbox/src/test/java/com/cloud/framework/starter/outbox/OutboxBatchValidationTest.java)通过容器注入的端口检查空批次、空元素及末项必填字段，覆盖联调、分区和可靠模式。

两个追加入口和批量发布入口通过接口的 `@NotEmpty`、`@SingleAggregateType` 及元素上的 `@NotNull @Valid` 完成参数校验。可靠模式在映射前显式比较事件数量和 `max-events-per-batch`，只有超过上限才拒绝。容量取决于外部配置，不在 `Require.satisfies` 谓词中读取。随后检查事务状态。direct 模式的[分区发布器](../framework-starter-outbox/src/main/java/com/cloud/framework/starter/outbox/publisher/PartitionedIntegrationEventPublisher.java)在单条和批量调用中都使用 `Function.identity()` 提供完整事件正文。`publishAll` 从首项取得共同的 `aggregateType`，将原列表一次传给 `PartitionedOperations.convertAndSendBatch`。每项分别通过 `IntegrationEventHeaders.from` 和 `aggregateId()` 提取身份头与分区键。

RabbitMQ 批量发布要求 `publisher-confirm`。每条消息有独立确认对象，整批共用一次确认等待超时。开始发送后，某条消息的退回或 NACK 不代表后续消息没有发出。失败直接传播，发布器不自动重试。见[批量发布和二进制消息验收](../framework-starter-tests/framework-starter-outbox-rabbitmq-test/docs/EventOutboxRabbitMqIT.md)。

### 可靠消息发布

可靠模式由 [IntegrationEventOutboxPublisher](../framework-starter-outbox/src/main/java/com/cloud/framework/starter/outbox/reliable/IntegrationEventOutboxPublisher.java) 依次调用 `PartitionedOperations.convertAndSend`。发送端口正常返回即表示该条已确认，无需查询适配器能力。以已校验的持久化记录作为来源，`payloadSupplier` 将原始 JSON 编码为 UTF-8 字节，`headersSupplier` 通过 `IntegrationEventHeaders.from` 提取[四个身份头](../../framework/docs/PROTOCOL.md#集成事件头和分区键)，并声明内容类型和编码。`aggregateType` 指定目的地，`aggregateId` 指定分区键。

每条发送前重新检查租约和补偿预算。单次批量调用无法在相邻确认之间执行检查，因此可靠模式逐条发送并等待确认，直接模式仍一次提交整个列表。发送配置错误、mandatory 退回、NACK、超时或中断均停止后续发送，按认领令牌恢复整批。只有全部确认成功后才尝试以原令牌提交完成状态。

[分区自动配置](../framework-starter-message-rabbitmq/src/main/java/com/cloud/framework/starter/message/rabbitmq/partitioned/PartitionedRabbitAutoConfiguration.java)在存在 `RabbitTemplate` 和 `RabbitPublisherConfirm` 时按路由策略注册 `@Lazy` 模板。两种路由共用以下发送配置。

```yaml
framework:
  rabbitmq:
    producer:
      reliability-mode: publisher-confirm
      confirm-timeout: 5s
```

- [纯消费上下文](../framework-starter-tests/framework-starter-outbox-rabbitmq-test/docs/PartitionedEventOutboxRabbitMqIT.md)仅使用拓扑和监听器，无需实例化发送模板。普通 Bean 直接注入模板时即触发创建，显式延迟获取则在首次解析时检查配置。
- [direct](../framework-starter-tests/framework-starter-outbox-rabbitmq-test/docs/EventOutboxRabbitMqIT.md) 默认发布器通过 `ObjectProvider.getIfAvailable()` 获取端口。模板创建失败会传播异常，不能降级为 Noop。仅消费的应用若引入 Outbox 并启用其默认发布器，也会触发发送端口解析。
- [reliable](../framework-starter-tests/framework-starter-outbox-jpa-rabbitmq-test/docs/ReliableEventOutboxJpaRabbitMqIT.md) 默认发布器显式使用 `@Lazy(false)`，即使全局延迟初始化也要在启动时解析 `PartitionedOperations`。

内置模板要求实际发布连接工厂支持关联确认和退回，且模板不能使用事务通道。每次发送前按实际消息检查 mandatory，批量在第一条发送前完成检查。退回优先于 ACK，无法路由使用 `MESSAGE_UNROUTABLE`（100403）。自定义端口负责保证同一确认契约，需用真实中间件验证不可路由、拒绝和超时。普通发送和延迟单条发送仍按原有生产者配置选择发送路径。

`framework.rabbitmq.producer.confirm-timeout` 绑定时检查整毫秒数在 1 至 `Long.MAX_VALUE` 之间，保留不足一毫秒的尾数截断语义。确认组件在创建时完成毫秒换算，直接构造遇到溢出以 `100004` 失败。单发和批发共用固定的等待时长，只有 `framework.rabbitmq.producer.reliability-mode=publisher-confirm` 满足要求。每条消息使用独立的 CorrelationData，保留发布和确认观测。线程中断后恢复中断标记。

消息体为原始 JSON 的 UTF-8 字节，`contentType=application/json`，`contentEncoding=UTF-8`。发送端不经过对象转换器，不附加 Java 类型头。消费侧使用 JSON 转换器及具体监听方法参数推断目标类型。应用自定义模板须正确配置关联确认、mandatory 和退回处理，避免后处理器改写载荷。

### 事件身份校验

创建方通过 `eventType()` 声明稳定的业务标识。追加时，信封工厂关闭专用写入器的日期时间数字时间戳输出，将完整事件逐条序列化一次。事件的 `payload` 为业务数据，信封的 `payload` 为包含身份字段及业务数据的 JSON 原文。数据库应使用能完整保留文本和时间精度的列，避免 JSON 类型自动重排或格式化。示例使用 H2 大文本和纳秒精度时间。首次投递、重试和补偿均读取同一份原文。

[OutboxEnvelopeValidator](../framework-starter-outbox/src/main/java/com/cloud/framework/starter/outbox/reliable/OutboxEnvelopeValidator.java) 在入库前及认领后首次发送前校验整批，核对批次归属、从零连续的顺序、事件 ID 唯一性和聚合类型一致性。各行的聚合 ID 可以不同，须与各自的 JSON 一致。发布时还核对总行数、状态、重试次数和认领令牌。校验通过前不写入或发送任何一条。

- 载荷必须是单个 JSON 对象，禁止重复字段、尾随内容及不能无损编码为 UTF-8 的字符。根对象必须包含非 null 的 `payload`，允许标量、对象和数组。按 JSON token 流检查，跳过业务数据和扩展属性的内部结构，不加载业务类。
- 根对象的 `eventId`、`eventType`、`aggregateType`、`aggregateId` 必须为非空白字符串，`occurredAt` 必须为 ISO-8601 时间字符串。前四项逐字比对，时间按 Instant 精确比对。应用使用命名策略或自定义序列化器时必须保持这些字段名及格式。

### Outbox 错误分类

受管入口保留 Bean Validation 约束违规。同批聚合类型由 `@SingleAggregateType` 校验，允许不同聚合 ID。技术组件 `IntegrationEventOutboxPublisher` 和 `IntegrationEventOutboxFallbackPublisher` 直接使用 `Require`，定时补偿和直接调用均无需方法校验代理。

| 错误码 | 触发条件 |
| --- | --- |
| `100001 ILLEGAL_ARGUMENT` | 追加超过单批上限，或发布、认领及补偿的显式参数校验失败 |
| `100002 ILLEGAL_STATE` | 事务上下文不符、预算耗尽、认领状态不一致或确认后提交状态时已失去所有权 |
| `100003 DEPENDENCY_MISSING` | 缺少 Validator 或 MethodValidationPostProcessor |
| `100004 CONFIGURATION_INVALID` | 受管端口未启用方法校验代理或未覆盖默认校验组 |
| `100005 SERIALIZATION_FAILED` | 写入事件 JSON 失败 |
| [`100500 ENVELOPE_INVALID`](../framework-starter-outbox/src/main/java/com/cloud/framework/starter/outbox/error/OutboxError.java) | 写入或恢复时信封无效，包括批次成员、顺序、聚合类型、JSON 格式或身份不一致 |

信封及序列化错误的诊断不包含载荷。认领后失败按发布路径恢复整批。数据库异常保留原类型，恢复异常作为抑制异常附加到原异常。失败回写未命中时记录 `CLAIM_LOST`。

## RabbitMQ 错误分类

[通用技术错误](../../framework/docs/TECH.md#框架错误归属)与[消息发送结果](../../framework/docs/TECH.md#分区发送确认)按失败原因区分。方法参数校验失败保留约束违规，内部诊断与对外消息分离。

| 错误码 | 触发条件 |
| --- | --- |
| `100001` | 提取的正文、分区键、二进制属性或延迟非法，延迟换算溢出 |
| `100002` | 初始化递归或等待中断、注册表返回非法分区数、选择器索引为空或越界、批量发送回调未返回有效的确认关联列表 |
| `100003` | 缺少所需的 Guava、监听容器工厂、Jakarta Validator 或 MethodValidationPostProcessor。监控摘要缺少 SHA-256 提供者时仅在观测边界内处理，不影响消息投递 |
| `100004` | 拓扑或监听目的地声明非法、目的地未配置、确认模式或连接设置不满足要求、mandatory 未开启、模板校验代理或组配置错误 |
| `100400` | 等待确认中断，恢复线程中断标记 |
| `100401` | 等待确认超时，发送结果不确定 |
| `100402` | NACK、确认结果为空、单条或批量确认被取消或等待确认时发生执行异常 |
| `100403` | 消息被退回而无法路由，优先于 ACK |

## 可靠 Outbox 仓库契约

可靠模式直接注入 [IntegrationEventOutboxRepository](../framework-starter-outbox/src/main/java/com/cloud/framework/starter/outbox/persistence/IntegrationEventOutboxRepository.java)。应用提供全部方法的实现，参考 [JPA 测试适配器](../framework-starter-tests/framework-starter-outbox-jpa-rabbitmq-test/src/test/java/com/cloud/framework/starter/outbox/jpa/rabbitmq/test/persistence/)。

1. 记录包含可空的认领令牌列，能保存 36 字符 UUID。设置事件 ID 唯一约束、批次顺序和原始载荷。为批次条件更新及状态、更新时间、批次 ID 扫描检查索引和执行计划。
2. 在同一业务事务中只插入新事件，重复 ID 不得覆盖旧记录。批次提交后成员固定。`findByBatchId` 按 `batchSequence` 升序返回整批，含每行实际的 `claimToken`。不得在事务中执行网络发布，也不要在提交回调的原线程中同步执行发布任务。
3. 每个状态变更使用独立短事务。认领匹配整批 `PENDING`、空令牌及原重试次数，写入 `PUBLISHING`、新令牌和认领时间。完成、失败和过期回收均匹配 `PUBLISHING`、批次 ID、令牌及原重试次数。零命中表示已失去所有权，部分命中必须抛出异常并回滚。成功清除令牌和失败摘要，整批写入 `PUBLISHED` 和发布时间。
4. 以已提交的批次状态作为检查点。查询只返回整批可处理的记录，必须先按批次核对总行数、状态、令牌和非负重试次数，再排序和分页。`findPendingBatchIds(limit)` 要求全批待发布且无令牌，按最早更新时间和批次 ID 排序。过期批次要求所有行均在截止时间前、处于发布中且持有同一非空令牌，按最早认领时间和批次 ID 排序。两类查询均要求全批重试次数一致。每轮各取一个有界页。重试次数已达到下调后上限的待发布批次仍要认领并标记为 `FAILED/RETRY_LIMIT_REACHED`，不发送、不重复计次。已有补偿次数的记录由扫描接管。
5. 仓库必须实现 `prepareClaim(batchId, token)`，仅投影全批条数及一致的重试次数，确认全批待发布且没有令牌。无候选时返回 `Optional.empty()`。存在候选时，`OutboxClaim` 须原样携带本次传入的批次 ID 和新令牌。即时发布和补偿发布都先检查两者，再判断是否跳过重试。任一不一致即抛出 `100002`，不认领、不读取载荷、不发送、不回写，诊断不包含令牌值。预查不授予所有权，认领仍依赖数据库条件更新。仅在认领成功且未超限后按批次 ID 读取完整载荷。
6. 超过单批上限时，凭令牌整批标为 `FAILED/BATCH_TOO_LARGE`。核实已送达的事件及消费幂等状态后再由服务侧处置。
7. 异常批次不占用正常分页名额，保留原记录供人工核对。仓库必须实现 `hasInconsistentBatches()` 做有界探测。示例 JPA 适配器检查混合状态、令牌异常、重试次数不一致或达到整数极限等情况。扫描预算允许时每轮最多报告一次 `framework.outbox.operations{outcome="inconsistent_batch"}`，含义为发现异常的扫描次数。核实 Broker、消费去重记录与持久化状态后按整批修复，恢复一致后自动重新纳入后续扫描。

可靠发布按批内顺序逐条等待确认。认领前启动单调时钟计量租约。扫描剩余时间不足时不开始新认领。每次发送前，剩余租约或扫描预算小于等于发送预留时间时停止。批内停止按当前发布路径的失败规则恢复整批，补偿失败计次。已确认的前缀会再次发送。最后一次确认成功后仍执行带令牌的条件提交，避免仅因耗时超预算而丢弃确认。预算不强行取消阻塞调用，整批正常耗时必须能容纳在租约和扫描预算内。

| 持久化原因 | 原子处理 |
| --- | --- |
| `SIGNAL_FAILED` | 释放本次认领，恢复待发布。即时重试遵循 Spring Retry 策略，不消耗补偿次数。 |
| `FALLBACK_FAILED` | 补偿发布失败，次数加一，未耗尽时恢复待发布。 |
| `LEASE_EXPIRED` | 整批认领时间早于截止点时按原令牌回收，次数加一。 |

补偿耗尽时同一事务写入 `FAILED` 和失败时间，禁止在 `lastError` 保存异常原文。更新失败时依赖后续租约回收。监控最老待发布年龄、过期数量、失败终态和扫描耗时，调度端负责调用频率、超时、报警和日志保留。租约需覆盖整批串行确认和状态提交耗时，节点时钟应同步。broker 已确认但数据库尚未提交时崩溃仍会重放，消费方必须按事件 ID 幂等。

## 事件日志聚合

`framework-starter-domain-eventstore`、`framework-starter-message-rabbitmq` 和 `framework-starter-outbox` 直接依赖 `framework-ratelimiter`。部署时使用包含 [IntervalCounter](../../framework/docs/TECH.md#间隔计数器) 的配套版本。每个计数维度持有独立实例，校验成功后记录正数，只有取得摘要的线程调用日志后端。一次日志输出阻塞时，同一窗口的后续计数仍能完成。输出仍在调用线程执行，日志后端可能阻塞该线程，跨窗口日志也可能乱序。

- [Noop 领域事件存储](../framework-starter-domain-eventstore/src/main/java/com/cloud/framework/starter/domain/eventstore/NoopDomainEventStore.java)和 [Noop 集成事件发布](../framework-starter-outbox/src/main/java/com/cloud/framework/starter/outbox/publisher/NoopIntegrationEventPublisher.java) 按事件数累计，单条与批量发布共享发布器实例的计数。
- [RabbitMQ 回调](../framework-starter-message-rabbitmq/src/main/java/com/cloud/framework/starter/message/rabbitmq/reliability/RabbitFailureWindow.java) 为否定确认、退回各持有一个窗口。退回按回调实例合并，`replyCode` 取触发本次摘要的值。
- [OutboxMonitor](../framework-starter-outbox/src/main/java/com/cloud/framework/starter/outbox/reliable/OutboxMonitor.java) 在构造时为每个结果绑定计数器，运行期只读映射。指标逐次上报，指标异常单独汇总。`PUBLISHED`、`SIGNAL_RETRY` 和 `LEASE_RECOVERED` 不输出逐次日志。
- [OutboxScanWindow](../framework-starter-outbox/src/main/java/com/cloud/framework/starter/outbox/reliable/OutboxScanWindow.java) 将一次扫描的轮数、处理数、发布数、失败数和受限次数合为不可变快照。线程按 ID 低四位选择 16 个槽之一，通过 CAS 整体提交。轮换成功者逐槽封存并求和，加上触发扫描，`lastBatchLimit` 使用该扫描的上限，结果按失败、受限、完成依次判定。遇到封存的写入重新读取窗口。每次扫描分配快照，竞争时可能重试，避免五个独立计数器跨窗口错位。统计与补偿扫描的调度及执行权互相独立。

[窗口单元测试](../framework-starter-outbox/src/test/java/com/cloud/framework/starter/outbox/reliable/OutboxScanWindowTest.java) 覆盖跨符号边界、饱和与并发守恒。[日志集成测试](../framework-starter-tests/framework-starter-logging-test/README.md) 验证输出级别、慢日志和实际一分钟间隔。

## 消息与补偿监控

可靠 Outbox 的追加、信号监听、发布和补偿组件通过构造器共享上下文内的 `OutboxMonitor`，无指标接收器时仍保留日志限频。生产代码从容器注入发布组件，避免绕过代理或失去共享监控。RabbitMQ 自动配置通过 `rabbitPublisherConfirm` 的方法参数 `ObjectProvider<RabbitMonitor>` 解析可选监控，缺少监控时仍可正常发送。

应用提供可唯一解析的 MeterRegistry，RabbitMQ 观测另需 Micrometer Observation 类。无指标后端时不要求应用引入 Actuator。默认配置不创建调度线程。各实例的计数可按窗口求和，同一共享数据库的 Outbox 积压由部署侧统一统计，避免跨实例重复累计。

| 名称 | 采集与含义 |
| --- | --- |
| `framework.rabbitmq.publisher` | publisher-confirm 模式按回调结果 `ack`、`nack`、`returned` 累加。退回后仍可能确认，不可相加作为发送量。 |
| `framework.outbox.operations` | 按固定 outcome 记录发布批次、即时重试、信号耗尽或拒绝、补偿重试、租约回收、更新失败、隔离、扫描失败和超时。同一批次可以产生多种结果。 |
| `framework.outbox.scan` | 每轮补偿扫描耗时，包括失败尝试。 |
| `framework.outbox.scan.last.seconds` | 最近扫描的心跳时间（Unix 秒），包含失败尝试。并发扫描分别计时，心跳保留最大时间戳。 |

[指标接收器](../framework-starter-outbox/src/main/java/com/cloud/framework/starter/outbox/reliable/OutboxMetricsConfiguration.java) 不访问仓库。[监控测试](../framework-starter-outbox/src/test/java/com/cloud/framework/starter/outbox/reliable/OutboxMetricsConfigurationTest.java) 验证并发扫描、心跳和故障隔离。

### RabbitMQ 队列监控验收

应用侧的 [RabbitMonitor](../framework-starter-message-rabbitmq/src/main/java/com/cloud/framework/starter/message/rabbitmq/reliability/RabbitMonitor.java) 负责发布回调计数和消息观测，不访问队列管理接口，不创建采样任务。运维侧启用 [RabbitMQ Prometheus 插件](https://www.rabbitmq.com/docs/prometheus)，按虚拟主机和队列采集普通分区与死信队列的明细。按需选择 `queue_coarse_metrics` 和 `queue_delivery_metrics`，控制队列数量和采集开销。也可使用提供同等数据的托管平台。

1. 暂停测试消费者后发布一批消息，核对 `rabbitmq_detailed_queue_messages_ready` 增长。恢复消费并延迟确认，核对 `rabbitmq_detailed_queue_messages_unacked`。结合处理速率或消息年龄判断滞后，检查节点健康与采集目标状态。
2. 触发不可重试异常或重试耗尽，核对应用侧处理失败、重试观测及死信队列读数。区分新增死信数和当前积压。回放并确认后验证积压清空和告警恢复。
3. 多实例消费同一队列时，每个逻辑队列只计一次。模拟采集失败，确认缺失或过期数据触发告警，不显示为零积压。同时核对应用侧发布确认、退回和 Outbox 积压告警。

[真实 Broker 测试](../framework-starter-tests/framework-starter-outbox-jpa-rabbitmq-test/docs/ReliableEventOutboxJpaRabbitMqIT.md)直接检查队列状态，外部采集、仪表盘与告警须在部署环境另行验收。

### Outbox 积压监控

应用调度补偿扫描。应用或数据库监控平台独立采集积压，同一数据库仅统计一次。以下示例按状态分别统计批次，表名、列名及枚举值按实际映射调整。用采集时间减去最早待发布创建时间得到最老等待时长。以租约截止时间核对超时认领。

```sql
SELECT status, COUNT(DISTINCT batch_id) AS batches,
       MIN(created_at) AS oldest_created_at,
       MIN(updated_at) AS oldest_updated_at
FROM integration_event_outbox
WHERE status IN ('PENDING', 'PUBLISHING', 'FAILED')
GROUP BY status
```

建议评估 `(status, batch_id, created_at)` 和 `(status, updated_at, batch_id)` 索引，按实际执行计划设置查询超时。部署验收时制造积压、过期认领和失败批次，核对数据库、仪表和告警恢复。分别告警扫描停滞、超时认领、失败终态和采集异常。只有查询成功且对应状态无记录时才按零批次处理，采集失败或过期应标为未知。

### 消息观测与告警

在应用提供 ObservationRegistry 和处理器后，`framework.rabbitmq.publish` 覆盖框架发送调用，`framework.rabbitmq.confirm` 单独记录单条或整批等待确认的耗时。带事件 ID 的 `framework.rabbitmq.event` 在框架发送结束时记录发布结果，直接使用 RabbitTemplate 时仅记录发送前的观测点。分区监听器按每次执行尝试记录耗时和异常。框架观测仅保留异常类型名，原异常继续交给调用方。方向是低基数维度，事件 ID、聚合 ID 和交换机的 SHA-256 摘要只放入高基数字段。摘要可关联，仍需限制访问。

跨进程传播依赖 Spring AMQP 原生观测。应用需配置追踪桥接和传播处理器，开启 `spring.rabbitmq.template.observation-enabled` 及所用监听器的观测（如 `spring.rabbitmq.listener.simple.observation-enabled`）。框架不写自定义追踪头。应用可以启用 `spring.rabbitmq.listener.simple.retry.enabled` 并通过面向 LISTENER 的 RabbitRetryTemplateCustomizer 配置可重试异常、次数和退避。业务异常分类由应用负责，需配合拒绝且不重排的恢复策略和死信拓扑，避免永久错误循环投递。

建议按调度周期检查外部采集状态和扫描心跳，重点告警持续增长的积压与最老年龄、新增死信、NACK、退回、重试耗尽及更新失败。数据库聚合需配置访问超时。补偿摘要记录调用方执行、全分区、最近批次上限、处理尝试数、发布数、错误数和预算受限次数。首次立即输出，后续按一分钟窗口在下一次触发时输出，尾部可能尚未刷新。外部调度器记录实际执行器与分片。精确计数以指标和持久化状态核对。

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
- `WebMvcExceptionHandler` 与 `WebFluxExceptionHandler` 的 `failure`、`validationFailure`、`methodValidationFailure`、`httpFailure` 统一返回 `ResponseEntity<Result<Void>>`；对外状态与错误语义见 [WebMVC](SCOPE.md#framework-starter-webmvc) 和 [WebFlux](SCOPE.md#framework-starter-webflux)。

### Web 校验异常分类

[WebMVC 处理器](../framework-starter-webmvc/src/main/java/com/cloud/framework/starter/webmvc/error/WebMvcExceptionHandler.java)和 [WebFlux 处理器](../framework-starter-webflux/src/main/java/com/cloud/framework/starter/webflux/error/WebFluxExceptionHandler.java)依据违规发生的调用位置分类。两个技术栈独立装配。

| 违规来源 | HTTP | 公开错误码 |
| --- | --- | --- |
| MVC 请求绑定、WebFlux 请求绑定、Spring 内建 Controller 入参校验 | 400 | `100020 REQUEST_INVALID` |
| 方法代理明确报告当前 Controller 方法的入参违规 | 400 | `100020 REQUEST_INVALID` |
| Controller 返回值、内部服务或消息端口的参数与返回值 | 500 | `100000 INTERNAL_ERROR` |
| 来源不明、空违规集合、混合来源、约束声明或校验器配置错误 | 500 | `100000 INTERNAL_ERROR` |

`HandlerMethodValidationException` 通过 `isForReturnValue()` 区分输入与输出。对于代理抛出的 `MethodValidationException`，核对目标类型、方法名、参数类型和校验方向。对于 `ConstraintViolationException`，每条路径都须指向当前处理方法的参数或跨参数约束。仅有异常类型不足以认定客户端错误。直接调用 `validationFailure(exception)` 时没有当前处理方法信息，普通代理异常按服务端故障处理。

处理器保留原始异常和违规路径，不把被拒绝的值、路径或内部诊断写入响应。服务端校验故障按[Web 异常日志采样](#web-异常日志采样)记录。请求体解析、协议状态、响应头以及技术和业务异常沿用各自的映射。

异常处理器只转换已经触发的校验异常。MVC 使用内建 Controller 方法校验。当前 Spring WebFlux 6.2.19 的实际请求测试中，单独在 Controller 方法上声明 `@NotNull` 未触发返回值校验。需要校验同步返回值时，应确保调用经过有效的方法校验代理。响应式流内元素须由应用在适当边界校验。

回归用例见 [MockMvc](../framework-starter-webmvc/src/test/java/com/cloud/framework/starter/webmvc/error/WebMvcExceptionHandlerTest.java)、[WebTestClient](../framework-starter-webflux/src/test/java/com/cloud/framework/starter/webflux/error/WebFluxExceptionHttpTest.java) 和[日志验证](../framework-starter-tests/framework-starter-logging-test/docs/StarterLoggingIT.md)。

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

## 跨工程错误码验收

[独立消费脚本](../framework-starter-tests/verify_consumers.py)在直接依赖检查之后、启动单模块探针之前执行[错误码检查](../framework-starter-tests/check_error_codes.py)。两个工程必须使用同版本、同一隔离仓库安装的制品。检查核对两个 BOM 与已安装的生产 JAR，当前覆盖 framework 的 9 个模块和 starter 的 14 个模块。测试模块不参与扫描。

[Java 探针](../framework-starter-tests/src/it/ErrorCodeProbe.java)使用已有 Spring Core 的类读取器遍历 JAR 内的接口继承关系，发现实现框架错误接口的枚举，包含间接实现。仅读取错误枚举的常量，无需实例化业务适配器。该进程独立运行，联合类路径不会加入后续 14 个单模块消费样例。framework 无需依赖 starter。

- 按 [跨工程错误码登记](../../framework/docs/TECH.md#跨工程错误码登记)核对模块、枚举全名、常量、六位码和完整公开消息。当前为 6 个枚举、17 个启用码。锁模块的 `100300–100319` 全段保留，锁配置错误共用 `100004`。每个枚举首项以 0 结尾，完整码唯一。缺项、未登记项或占用保留段（含领域事件存储的 `100520–100539`）均使验收失败。
- 对每个错误构造带内部诊断和原因的 `FrameworkException`，核对异常公开消息、`Result` 和 `PageResult` 的码及消息，确保响应无业务数据和诊断文本。`getMessage()` 保留内部诊断。
- 新增错误须先核对归属并更新登记表、[验收清单](../framework-starter-tests/check_error_codes.py)和[反例测试](../framework-starter-tests/test_verify_error_codes.py)。已发布编号不得修改、复用或重新分配。

## 发布前检查

先按[测试镜像选择](#测试镜像选择)核对本地镜像。以下命令在仓库根目录执行，使用 JDK 17、Maven 3.9、Python 3.9+ 和 Docker。新建隔离仓库用于安装和消费，两工程的生产制品安装在主仓库，三方依赖可从只读后备仓库解析。自定义本地仓库时替换后备路径。每一步成功后再执行下一步。

```bash
repo="$(mktemp -d)"
export MAVEN_ARGS="-Dmaven.repo.local.tail=$HOME/.m2/repository"
mvn -f ../framework/pom.xml -Dmaven.repo.local="$repo" clean install
mvn -Dmaven.repo.local="$repo" -Pintegration-tests clean install
mvn -Dmaven.repo.local="$repo" dependency:tree -Dscope=compile
python3 -B framework-starter-tests/verify_consumers.py "$repo"
python3 -B -m unittest discover -s framework-starter-tests -p 'test_verify_*.py'
```

- [消费验证脚本](../framework-starter-tests/verify_consumers.py)核对 reactor、已安装 BOM、生产 JAR 和测试模块安装隔离。随后生成 Maven 依赖清单并调用[直接依赖检查](../framework-starter-tests/check_dependencies.py)，按解析出的类检查生产、单元和集成测试的显式 Java 导入。该静态检查不涵盖反射、字符串或全部全限定名。生产 starter 之间禁止直接依赖，第三方库由消费方提供。测试使用的 JUnit API、参数化支持、引擎及其他库按需声明 test 作用域。
- 脚本在临时目录建立 14 个独立类路径，导入两份管理 POM，按[接入约定](SCOPE.md#使用方依赖)无版本号引入对应 starter 和所需技术栈。逐个编译、加载自动配置并运行最小调用，检查只解析当前安装的单个 starter。两个审计模块先在移除 Jackson 的独立进程中验证[默认关闭及非法开关拒绝启动](../framework-starter-tests/src/it/DisabledAuditProbe.java)，启用探针按接入文档单独声明依赖，通过 Spring Boot 自动发现配置。[核心探针](../framework-starter-tests/src/it/audit/AuditProbe.java) 在没有 Spring Web、Spring TX、Actuator 和 MeterRegistry Bean 的环境下验证默认关闭、正常写入和强制故障传播。[写入探针](../framework-starter-tests/src/it/audit-actuator/AuditProbe.java) 注入写入端口并核对内存仓库中唯一事件的结构化数据。CosId、Redis 锁及领域事件存储探针直接调用普通技术接口，分别验证空白发号器名称、空白键段和批内 null 元素均被拒绝。领域事件存储、Outbox 和 RabbitMQ 探针分别连续调用 Noop 存储、Noop 发布器和否定确认回调，验证单独引入时可加载计数器。Outbox 探针检查稳定事件类型和身份头，并检查消费类路径不含 MapStruct、`framework-core`、RabbitMQ Starter、Spring AMQP 和 RabbitMQ 客户端。[直接模式探针](../framework-starter-tests/src/it/outbox/DirectOutboxProbe.java) 在移除 Jackson、Spring TX、Spring Retry 和 Micrometer Core 的进程中调用受管发布和追加端口，另在移除 Hibernate Validator 的进程中验证启动失败。[可靠模式探针](../framework-starter-tests/src/it/outbox/ReliableOutboxProbe.java) 在没有指标后端和其他 starter 的进程中模拟事务同步，检查末项扩展属性无效时零写入、零回调，以及有效事件的信封和提交回调。退出模拟事务后，通过自定义 `PartitionedOperations` 核对快照字节、身份头、内容属性、分区键及按原令牌完成的结果。真实提交与投递由 JPA 和 RabbitMQ 集成测试覆盖。RabbitMQ 探针还启动独立 Spring 上下文，在没有指定消息转换器时通过监听方法将字符串 `42` 转为整数。WebMVC 与 WebFlux 探针分别在独立类路径上连续两次转换同一技术异常和同类型未知异常，按独立预期核对 HTTP 500、错误码 `100001` 和 `100000`、标准消息和空数据。通用自动配置探针通过静态工厂验证日期转换，JPA 探针验证约定的表名和引用标记。MyBatis-Plus 额外使用 H2 执行表名改写后的插入和查询。探针不验证真实生产方言、CosId 多节点分配及物理时钟回拨、XXL-JOB 管理端注册或外部服务迁移。
- [直接 Outbox 探针](../framework-starter-tests/src/it/outbox/DirectOutboxProbe.java)验证精简类路径、缺少校验提供者时启动失败，以及跨目标和末项非法时的整批拒绝。[可靠 Outbox 探针](../framework-starter-tests/src/it/outbox/ReliableOutboxProbe.java)在无 RabbitMQ 的独立类路径上，先通过注入的分区端口验证末项为 null 时整批拒绝，再使用同一目标、不同聚合 ID 的扩展事件和默认事件。核对非法及超限批次零写入、零信号，达到上限的合法批次冻结两份快照并只注册一个提交后信号。仓库返回旧令牌时验证零认领、零发送，恢复令牌透传后继续发布。手动调用发布入口，逐条核对顺序、分区键、消息头和 UTF-8 正文，最后核对整批完成。真实事务提交及 RabbitMQ 发布确认另由 [JPA 与 RabbitMQ 集成测试](../framework-starter-tests/framework-starter-outbox-jpa-rabbitmq-test/docs/ReliableEventOutboxJpaRabbitMqIT.md)覆盖。
- 正式发布时在相同命令上追加 `--release`，即 `python3 -B framework-starter-tests/verify_consumers.py "$repo" --release`。项目、BOM 或解析的 JAR 依赖含 SNAPSHOT 时检查失败。开发快照回归不能替代正式版本验收。核对依赖树、真实环境和消费方迁移结果后再发布。
