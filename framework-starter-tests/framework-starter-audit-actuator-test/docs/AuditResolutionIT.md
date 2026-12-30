# AuditResolutionIT

[测试源码](../src/test/java/com/cloud/framework/starter/audit/actuator/test/AuditResolutionIT.java) 使用真实 Spring 代理和内存写入器，核对运行期目标类型、故障传播及业务调用次数。使用 JDK 17 和 Maven 3.9，无需外部服务。

在工程根目录执行

```bash
mvn -Pintegration-tests -pl :framework-starter-audit-actuator-test -am verify -Dit.test=AuditResolutionIT
```

| 场景 | 观察点及预期 |
| --- | --- |
| 可预测具体类型的懒加载 Bean | JDK 和 CGLIB 代理在首次取 Bean 前已有 REQUIRED 定义，目标仍未实例化。两次调用共享该定义并分别写入 actual 动作 |
| 并发只读访问 | 两种代理各由 8 个线程调用，各线程均读取同一份启动定义，分别写入 8 条记录，无故障诊断 |
| 已知审计接口但无法预测实现 | 启动失败，错误指出需提供具体目标类型 |
| FactoryBean 产品 | 启动时按具体产品类型编译继承自接口的 contract 动作，调用后仍为原定义 |
| 仅实现类可见的声明 | 两种代理分别执行两轮，每轮两个 BEFORE_INVOKE 诊断均使用实现类的方法签名，尽力执行业务一次，强制抛 100540，未写入，注册表始终无对应条目 |
| 初始化期间调用 | 索引发布前按声明策略处理，发布后强制调用成功写入 |
| 入参和出参表达式求值失败 | `BEFORE_INVOKE` 与 `AFTER_INVOKE` 的来源分别为完整声明类名加 `#before(java.lang.String)` 和 `#after()`，不含实参值 |
| 同一异常实例 | WRITE 来源为写入器类型名。保留原业务异常和 WRITE 诊断，附加一条 cause 为空的 100540 |

检查本模块 `target/failsafe-reports/`，预期 8 项通过，无跳过。真实持久化边界见 [AuditAtomicityIT](AuditAtomicityIT.md)。
