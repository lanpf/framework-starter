package com.cloud.framework.starter.audit.actuator.aa;

import com.cloud.framework.audit.Audit;

import java.lang.reflect.Method;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * 失败规则的默认值，启动扫描 {@link Audit} 方法时按方法声明的返回类型匹配，匹配后补全注解上未声明的部分。
 *
 * <p>多个 profile 按 {@code @Order} 取第一个 {@link #supports} 为 true 的；都不匹配则不补全。
 * 注解上显式声明的 {@code failureWhen} / {@code onFailure} 优先；{@code onFailure} 声明后整体替换默认值，不按 name 合并。
 *
 * <p>匹配发生在启动期，运行期不再匹配。
 */
public interface AuditFailureProfile {

    /** 该 profile 是否适用于此方法，通常按声明的返回类型判断。 */
    boolean supports(Method method);

    /** 默认的 failureWhen（SpEL）；为空表示正常返回即成功。 */
    default String failureWhen() {
        return "";
    }

    /** 默认的失败字段，保持声明顺序。 */
    List<Field> onFailure();

    /**
     * 归一化审计里看到的 {@code #exception}，例如把任意异常包装成统一的基类。
     * 只影响审计，业务调用方拿到的仍是原异常。
     */
    default Throwable normalize(Throwable throwable) {
        return throwable;
    }

    record Field(String name, String value) {
    }

    static Field field(String name, String value) {
        return new Field(name, value);
    }

    /** 返回值为 {@code returnType}（或其子类型）的方法，如 {@code Result}。 */
    static AuditFailureProfile forReturnType(Class<?> returnType, String failureWhen, Field... onFailure) {
        return new SimpleAuditFailureProfile(
                method -> returnType.isAssignableFrom(method.getReturnType()),
                failureWhen, List.of(onFailure), UnaryOperator.identity());
    }

    /** 匹配所有方法，用作兜底（抛异常风格）；{@code failureWhen} 为空。 */
    static AuditFailureProfile forAll(UnaryOperator<Throwable> normalizer, Field... onFailure) {
        return new SimpleAuditFailureProfile(method -> true, "", List.of(onFailure), normalizer);
    }

    static AuditFailureProfile forAll(Field... onFailure) {
        return forAll(UnaryOperator.identity(), onFailure);
    }
}
