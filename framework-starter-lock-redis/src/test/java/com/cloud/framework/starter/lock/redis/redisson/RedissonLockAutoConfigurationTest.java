package com.cloud.framework.starter.lock.redis.redisson;

import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.lock.redis.RedisLockProperties;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;

import java.lang.reflect.Proxy;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RedissonLockAutoConfigurationTest {

    @Test
    void shouldRejectWatchdogMismatchWithConfigurationErrorAndExplicitDiagnostic() {
        RedisLockProperties properties = new RedisLockProperties();
        properties.setLeaseTime(Duration.ofSeconds(45));
        Config config = new Config().setLockWatchdogTimeout(30_000);
        RedissonClient client = (RedissonClient) Proxy.newProxyInstance(RedissonClient.class.getClassLoader(),
                new Class<?>[]{RedissonClient.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("getConfig")) {
                        return config;
                    }
                    throw new AssertionError(method);
                });

        FrameworkException failure = assertThrows(FrameworkException.class,
                () -> new RedissonLockAutoConfiguration().redissonLockProvider(client, names -> "key", properties));

        assertSame(FrameworkError.CONFIGURATION_INVALID, failure.getError());
        assertEquals("100004", failure.getErrorCode());
        assertEquals("FRAMEWORK: Invalid configuration", failure.getErrorMessage());
        assertEquals("Redisson lockWatchdogTimeout must match framework.lock.redis.lease-time", failure.getMessage());
    }

    @Test
    void shouldAlignWatchdogTimeoutWithLeaseTimeBeforeCreatingClient() {
        RedisLockProperties properties = new RedisLockProperties();
        properties.setLeaseTime(Duration.ofSeconds(45));
        Config config = new Config();

        new RedissonLockAutoConfiguration().redisLockWatchdogCustomizer(properties).customize(config);

        assertEquals(Duration.ofSeconds(45).toMillis(), config.getLockWatchdogTimeout());
    }
}
