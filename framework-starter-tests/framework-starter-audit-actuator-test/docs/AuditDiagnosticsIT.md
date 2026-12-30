# AuditDiagnosticsIT

[测试源码](../src/test/java/com/cloud/framework/starter/audit/actuator/test/AuditDiagnosticsIT.java)验证两个 starter 对非法审计开关均以 `100004` 拒绝启动，并检查处理器隔离、指标和限频的独立性，以及强制审计异常到达两个 Web 入口后的日志采样。使用 JDK 17 和 Maven 3.9，无需 Docker。

```bash
mvn -Pintegration-tests -pl :framework-starter-audit-actuator-test -am verify -Dit.test=AuditDiagnosticsIT
```

| 观察点 | 预期 |
| --- | --- |
| 配置条件 | 核心统一入口和独立 Actuator 适配器分别拒绝拼写错误、数字（`0`、`1`）、`off`、空串和带空格的布尔值，根因指出 `framework.audit.enabled` 仅允许 true 或 false |
| 关闭保护 | 仅注册核心自动配置并显式设置 FALSE，普通声明允许启动，仅执行强制声明检查，不装配审计 Advisor、拦截器或写入器。强制声明导致启动失败 |
| MVC 与 WebFlux | 两条 HTTP 测试路径分别调用真实代理 20 次，仓库适配器每次报告失败，每次响应 500，各自只打印一条 Controller 技术异常 WARN |
| 自定义诊断异常 | 两种策略各触发 50 次，尽力审计保留返回值，强制审计保留原写入故障原因，每种策略立即输出一条诊断，关闭后仍为两条 |
| 自定义快照 | 覆盖无效入参和出参快照。尽力审计保留返回值，强制审计报告 100540，入参失败执行零次，出参失败执行一次，均不写入 |
| 容量与并发 | 40 个尽力分类只放行 32 个。8 线程并发报告同一强制故障 200 次，指标增加 200，输出一条 ERROR，只含错误码和安全上下文 |
| 分键与实例隔离 | 同一错误码的不同消息仅放行一次。阶段、来源、错误码、策略或实例变化后可独立输出，日志不附加异常对象 |
| 指标后端故障 | 注册指标时抛出运行时异常。两种策略各三次写入仍产生六次尝试和两条诊断，原调用语义不变，不触发兜底 |
| 兜底并发 | 8 线程同键调用失败处理器 200 次，原处理器执行 200 次，兜底输出一次。改变处理器异常类型后再放行一次 |
| 日志后端故障 | 默认处理器及自定义处理器兜底分别注入日志异常，验证不递归、许可不退还、业务结果及原始失败原因不变，默认处理器仍逐次计量 |
| 有无指标后端 | 两种策略各写入失败 20 次，合计尝试 40 次并输出两条诊断。有指标时各计 20 次，没有阻断 |
| 调用前故障 | 强制审计阻止业务执行 10 次，阻断指标为 10，输出一条 BLOCKED。尽力审计保留结果 |

在本模块 target/failsafe-reports 核对 13 项成功。日志断言只统计指定 Logger 的对应消息。示例方法没有业务副作用，实际应用的原子性验证见 [AuditAtomicityIT](AuditAtomicityIT.md)。

## 真实间隔复验

[AuditIntervalProbe](../src/test/java/com/cloud/framework/starter/audit/actuator/test/AuditIntervalProbe.java) 使用生产配置和单调时钟。单独运行以免延长普通回归。先在工程根目录安装同版本依赖，再进入本测试模块构造测试类路径。

```bash
mvn -Pintegration-tests -pl :framework-starter-audit-actuator-test -am install
cd framework-starter-tests/framework-starter-audit-actuator-test
mvn test-compile dependency:build-classpath -DincludeScope=test -Dmdep.outputFile=target/interval.cp
java -cp "target/test-classes:$(cat target/interval.cp)" com.cloud.framework.starter.audit.actuator.test.AuditIntervalProbe
```

默认处理器和兜底分别在首次调用放行、立即重复及第 58 秒拒绝。第 60 秒无主动汇总，再次调用各放行一次，紧接的重复被抑制。默认路径五次失败均计入指标，两个 Logger 各有两条输出。以进程退出码 0 为通过，运行期间避免系统休眠。受控时间下的精确到期与时钟回绕由 framework 的 `IntervalRateLimiterTest` 验证。
