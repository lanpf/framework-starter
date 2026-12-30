package com.cloud.framework.starter.lock.redis;

import com.cloud.framework.core.naming.NamespaceResolver;
import com.cloud.framework.core.naming.Namespaced;
import com.cloud.framework.core.naming.ResourceNameResolver;
import com.cloud.framework.starter.lock.redis.redisson.RedissonLockAutoConfiguration;
import com.cloud.framework.starter.lock.redis.springintegration.SpringIntegrationLockAutoConfiguration;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.lock.LockProvider;
import com.cloud.framework.starter.lock.redis.redisson.RedissonLockProvider;
import com.cloud.framework.starter.lock.redis.springintegration.SpringIntegrationLockProvider;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

class RedisLockResourceNameResolverTest {

    @Test
    void shouldRejectInvalidSegmentsBeforeNormalizationWithBothProviders() {
        ResourceNameResolver resolver = names -> fail("Invalid keys must never reach the resolver");
        for (LockProvider provider : providers(resolver)) {
            for (String[] names : new String[][] {null, {}, {"orders", null}, {"orders", " "}, {""}}) {
                assertEquals("100001", assertThrows(FrameworkException.class, () -> provider.obtain(names)).getErrorCode());
            }
        }
    }

    @Test
    void shouldRejectBlankResolvedKeysAndMissingLocks() {
        for (LockProvider provider : providers(names -> " ")) {
            assertEquals("100002", assertThrows(FrameworkException.class, () -> provider.obtain("orders")).getErrorCode());
        }
        LockProvider empty = new SpringIntegrationLockProvider(key -> null, names -> "orders");
        assertEquals("100002", assertThrows(FrameworkException.class, () -> empty.obtain("orders")).getErrorCode());
    }

    private static List<LockProvider> providers(ResourceNameResolver resolver) {
        return List.of(new SpringIntegrationLockProvider(key -> fail("Unexpected registry call"), resolver),
                new RedissonLockProvider(null, resolver, new RedisLockProperties()));
    }

    @Test
    void shouldPassThroughLockNameForSpringIntegration() {
        ResourceNameResolver resolver = new SpringIntegrationLockAutoConfiguration().lockResourceNameResolver();

        assertEquals("create-order:1001", resolver.resolve("create-order", "1001"));
    }

    @Test
    void shouldExplicitlyApplyNamespaceForRedisson() {
        RedisLockProperties properties = new RedisLockProperties();
        properties.setNamespace("order-service");
        ResourceNameResolver resolver = new RedissonLockAutoConfiguration().lockResourceNameResolver(
                properties,
                Namespaced::getNamespace
        );

        assertEquals("order-service:create-order:1001", resolver.resolve("create-order", "1001"));
    }

    @Test
    void shouldApplyApplicationNameForRedissonWhenNamespaceIsMissing() {
        ResourceNameResolver resolver = new RedissonLockAutoConfiguration().lockResourceNameResolver(
                new RedisLockProperties(),
                namespaced -> "order-service"
        );

        assertEquals("order-service:create-order:1001", resolver.resolve("create-order", "1001"));
    }

    @Test
    void shouldUseProvidedNamespaceResolverForRedisson() {
        NamespaceResolver namespaceResolver = namespaced -> "shared-service";
        ResourceNameResolver resolver = new RedissonLockAutoConfiguration().lockResourceNameResolver(
                new RedisLockProperties(),
                namespaceResolver
        );

        assertEquals("shared-service:create-order:1001", resolver.resolve("create-order", "1001"));
    }
}
