# MethodAuditIT

测试源码见 [MethodAuditIT.java](../src/test/java/com/cloud/framework/starter/audit/actuator/test/MethodAuditIT.java)。从工程根目录运行

```bash
mvn -Pintegration-tests -pl :framework-starter-audit-actuator-test -am verify -Dit.test=MethodAuditIT
```

测试工程显式引入审计核心与 Actuator 写入适配器。测试显式启用 `framework.audit.enabled=true`，为上下文提供 ObjectMapper、可信主体、固定时钟和受控写入器。生产接入须从认证上下文读取主体，禁止照搬测试常量。

| 场景 | 手工观测及预期 |
| --- | --- |
| 正常发布 | 在 onlyEvent 断点检查唯一事件，主体 alice，类型 config.publish.SUCCESS，入参版本为 [1]，出参为 [1, 2]，token 按原值保留 |
| 标量关联标识 | 数字型 correlationId 转为字符串写入 AuditEvent.data |
| 双向快照 | 方法向同一列表加入 2，调用方再加入 3，事件仍保留调用前 [1] 和返回时 [1, 2] |
| 异常前修改 | 保留原始异常和调用前版本列表，结果为 FAILURE |
| 出参序列化失败 | 循环引用不影响原始返回对象，after_invoke 计数一次 |
| 默认实现缺少 ObjectMapper | 核心与写入适配器分别启动失败，指出缺失的 Bean |
| Actuator 外部记录 | 缺少策略、主体、时间、资源类型、动作或结果时以 `100001` 拒绝，先于快照解析且零写入。空白关联标识不写入数据 |
| Actuator 结构化读取 | 以 `100006` 拒绝空值、非对象、非法 JSON 和多根节点，不写入部分事件，保留高精度小数 |
| 入参求值或序列化失败 | 入参表达式取不到属性或循环引用超限时记录不写入，before_invoke 指标两次，业务正常返回 |
| Result 失败 | 输出只有公开错误码和消息，空关联标识省略 |
| 方法抛错 | 框架异常保留公开错误，未知异常使用内部错误，原异常实例返回给调用方 |
| 单独装配 Actuator 写入器 | 仅注册写入适配器与仓库，确认存在一个写入器且未引入方法审计核心配置 |
| 主体空白 | 尽力审计降级，业务正常返回，仓库为空，before_invoke 一次 |
| 动态资源无效 | 尽力审计降级，业务正常返回，仓库为空，before_invoke 一次 |
| 构造失败 | 条件求值失败或输出提取失败时业务正常返回，仓库为空，after_invoke 指标两次 |
| 强制审计双重失败 | 保留原业务异常，suppressed 中的框架异常保留写入故障原因 |
| 强制审计出参提取失败 | 传播 `100540`，after_invoke 一次，无残缺记录 |
| 尽力审计写入失败 | 写入器抛普通异常被忽略，业务返回值与异常保持不变，write 指标两次 |
| 核心单独启用 | 分别缺少 Clock 或 AuditRecorder 时，刷新失败并指出缺失的类型 |
| 组合装配缺少主体解析器或仓库 | 上下文刷新失败并指出缺失的类型 |
| 接口声明 | 自定义条件命中 FAILURE，只提取 reason |
| 原值保留 | 检查主体、动作、关联标识、入参和失败消息按原值写入，调用方仍收到原消息 |
| 旧调用方迁移 | 检查具名请求参数、Result.data 字段与 Action 名称解析 |
| 主体解析入参 | 解析器收到目标方法、目标类型与实参，可从入参基类回退取主体 |
| 严重错误 | 写入器抛出的 LinkageError 传播至调用方 |

在本模块 `target/failsafe-reports/` 检查 24 项通过、零失败和跳过。内存仓库验证同步写入，不覆盖生产存储持久性、故障补写或日志采集系统。
