package com.cloud.framework.starter.audit.definition;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.starter.audit.ConcurrentProbe;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public class CompilationProbe {
    @Audit(resourceType = "item")
    public void call() {}

    public static void failure(int threads, int round) throws Exception {
        Method method = CompilationProbe.class.getMethod("call");
        Audit audit = method.getAnnotation(Audit.class);
        var registry = new AuditDefinitionRegistry();
        var attempts = new AtomicInteger();
        var problem = new IllegalArgumentException("compilation");
        registry.register(Map.of(), new AuditDefinitionFactory((m, type, annotation) -> {
            attempts.incrementAndGet();
            throw problem;
        }, List.of()));
        ConcurrentProbe.run("compile-failure", threads, round, i -> {
            try {
                registry.resolve(CompilationProbe.class, method, audit);
                throw new AssertionError("unexpected compilation success");
            } catch (IllegalArgumentException failure) {
                if (failure != problem) {
                    throw failure;
                }
                return 1;
            }
        }, failures -> {
            if (failures != ConcurrentProbe.OPERATIONS || attempts.get() < 2 || attempts.get() > failures) {
                throw new AssertionError("retry mismatch");
            }
            return attempts.get();
        });
    }
}
