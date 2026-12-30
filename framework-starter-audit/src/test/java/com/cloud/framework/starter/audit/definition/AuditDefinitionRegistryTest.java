package com.cloud.framework.starter.audit.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.kernel.error.FrameworkException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

class AuditDefinitionRegistryTest {

    @Test
    void shouldRejectReplacementEvenAfterAnEmptyScan() throws Exception {
        var registry = new AuditDefinitionRegistry();
        registry.register(Map.of());
        var failure = assertThrows(FrameworkException.class, () -> registry.register(Map.of()));
        assertEquals("100002", failure.getErrorCode());
        assertNull(registry.get(Service.class.getMethod("save"), Service.class));
    }

    @Test
    void shouldKeepOverloadsAndInheritedMethodsSeparateAfterScanning() throws Exception {
        var registry = new AuditDefinitionRegistry();
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("service", new Service());
        beans.registerSingleton("child", new Child());
        var factory = new AuditDefinitionFactory(
                (method, type, args) -> type.getSimpleName() + method.getParameterCount(), List.of());
        new AuditDefinitionScanner(beans, factory, registry).afterSingletonsInstantiated();

        Method method = Service.class.getMethod("save");
        assertSame(registry.get(method, Service.class), registry.get(Contract.class.getMethod("save"), Service.class));
        assertEquals("Service0", registry.get(method, Service.class).action().getValue());
        assertEquals("Service1", registry.get(Service.class.getMethod("save", String.class), Service.class)
                .action().getValue());
        assertEquals("Child0", registry.get(method, Child.class).action().getValue());
        String signature = Service.class.getName() + "#save()";
        assertEquals(signature, registry.get(method, Service.class).methodSignature());
        assertEquals(signature, registry.get(method, Child.class).methodSignature());
        assertEquals(Service.class.getName() + "#save(java.lang.String)",
                registry.get(Service.class.getMethod("save", String.class), Service.class).methodSignature());
    }

    @Test
    void shouldFormatErasedParametersWithoutModifiersReturnTypeOrThrowsClause() throws Exception {
        Method method = Service.class.getMethod("convert", int.class, List.class, String[][].class);
        assertEquals(Service.class.getName() + "#convert(int,java.util.List,java.lang.String[][])",
                AuditDefinition.formatMethodSignature(method));
    }

    interface Contract {
        @Audit(resourceType = "order", action = "contract")
        void save();
    }

    static class Child extends Service {}

    static class Service implements Contract {
        @Override
        @Audit(resourceType = "order")
        public void save() {}

        @Audit(resourceType = "order")
        public void save(String value) {}

        public <T> T convert(int index, List<T> values, String[]... names) throws Exception {
            return values.get(index);
        }
    }
}
