package com.cloud.framework.starter.audit.definition;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ClassUtils;

/** 按目标类型和方法索引审计定义。常规读取只查缓存，实际类型延迟确定时才补编译。 */
public final class AuditDefinitionRegistry {

    private volatile Index index = new Index(Map.of(), null);
    private final ThreadLocal<Boolean> compiling = new ThreadLocal<>();

    /** 完整复制两级索引后一次性注册，读者不会看到部分扫描结果。 */
    public void register(Map<Class<?>, Map<Method, AuditDefinition>> index) {
        register(index, null);
    }

    void register(Map<Class<?>, Map<Method, AuditDefinition>> definitions, AuditDefinitionFactory factory) {
        index = new Index(definitions, factory);
    }

    public AuditDefinition get(Method method, Class<?> targetType) {
        Class<?> target = ClassUtils.getUserClass(targetType);
        Map<Method, AuditDefinition> entries = index.definitions.get(target);
        return entries == null ? null : entries.get(AopUtils.getMostSpecificMethod(method, target));
    }

    /** 同一版本、目标类型和具体方法共享本轮编译结果。失败不缓存，后续调用可发起新一轮。 */
    public AuditDefinition resolve(Class<?> target, Method method, Audit audit) {
        Index snapshot = index;
        Class<?> type = ClassUtils.getUserClass(target);
        Method specific = AopUtils.getMostSpecificMethod(method, type);
        AuditDefinition existing = snapshot.find(type, specific);
        if (existing != null) {
            return existing;
        }
        Require.state(snapshot.factory != null,
                () -> FrameworkException.illegalState("Audit definition unavailable for " + specific));
        Audit actual = method.equals(specific) ? audit : AnnotatedElementUtils.findMergedAnnotation(specific, Audit.class);
        return compile(snapshot, new Key(type, specific), actual == null ? audit : actual);
    }

    private AuditDefinition compile(Index snapshot, Key key, Audit audit) {
        CompletableFuture<AuditDefinition> result = new CompletableFuture<>();
        boolean nested = Boolean.TRUE.equals(compiling.get());
        try {
            CompletableFuture<AuditDefinition> active = snapshot.pending.putIfAbsent(key, result);
            if (active != null) {
                // 扩展回调不能等待正在编译的定义，避免递归自等或跨线程环路。
                Require.state(!nested, "Recursive audit definition resolution");
                return await(active);
            }
            AuditDefinition definition;
            try {
                compiling.set(true);
                definition = snapshot.compileIfAbsent(key, audit);
            } catch (Throwable failure) {
                // 先结束本轮登记，再唤醒等待者。显式包装一层，保留解析器自身抛出的 CompletionException。
                snapshot.pending.remove(key, result);
                result.completeExceptionally(new CompletionException("Audit definition compilation failed", failure));
                throw failure;
            }
            snapshot.pending.remove(key, result);
            result.complete(definition);
            return definition;
        } finally {
            if (!nested) {
                compiling.remove();
            }
        }
    }

    private static AuditDefinition await(CompletableFuture<AuditDefinition> active) {
        try {
            return active.join();
        } catch (CompletionException wrapper) {
            if (wrapper.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            if (wrapper.getCause() instanceof Error error) {
                throw error;
            }
            throw wrapper;
        }
    }

    private record Key(Class<?> target, Method method) {}

    private static final class Index {
        private final AuditDefinitionFactory factory;
        private final ConcurrentHashMap<Class<?>, Map<Method, AuditDefinition>> definitions = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<Key, CompletableFuture<AuditDefinition>> pending = new ConcurrentHashMap<>();

        Index(Map<Class<?>, Map<Method, AuditDefinition>> definitions, AuditDefinitionFactory factory) {
            this.factory = factory;
            definitions.forEach((type, methods) -> this.definitions.put(type, new ConcurrentHashMap<>(methods)));
        }

        AuditDefinition find(Class<?> target, Method method) {
            Map<Method, AuditDefinition> methods = definitions.get(target);
            return methods == null ? null : methods.get(method);
        }

        AuditDefinition compileIfAbsent(Key key, Audit audit) {
            // 先前的编译可能在首次查询与取得执行权之间完成。
            AuditDefinition existing = find(key.target(), key.method());
            if (existing != null) {
                return existing;
            }
            AuditDefinition definition = factory.create(key.target(), key.method(), audit);
            definitions.computeIfAbsent(key.target(), ignored -> new ConcurrentHashMap<>()).put(key.method(), definition);
            return definition;
        }
    }
}
