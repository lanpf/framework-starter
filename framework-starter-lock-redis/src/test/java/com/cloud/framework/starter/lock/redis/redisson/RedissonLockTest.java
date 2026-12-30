package com.cloud.framework.starter.lock.redis.redisson;

import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RedissonLockTest {

    @Test
    void shouldRejectOverflowBeforeUsingRedisson() {
        AtomicReference<Object[]> calls = new AtomicReference<>();
        RLock delegate = rLock(calls);
        Duration tooLong = Duration.ofNanos(Long.MAX_VALUE).plusNanos(1);
        FrameworkException failure = assertThrows(FrameworkException.class,
                () -> new RedissonLock(delegate, tooLong, false));
        assertSame(FrameworkError.CONFIGURATION_INVALID, failure.getError());
        assertEquals("100004", failure.getErrorCode());
        assertEquals("FRAMEWORK: Invalid configuration", failure.getErrorMessage());
        assertEquals("framework.lock.redis.lease-time must fit in nanoseconds.", failure.getMessage());
        assertTrue(failure.getCause() instanceof ArithmeticException);
        assertTrue(calls.get() == null);
    }

    @Test
    void shouldUseWatchdogOverloadWhenAutoRenewalIsEnabled() throws InterruptedException {
        AtomicReference<Object[]> invocationArguments = new AtomicReference<>();
        RLock delegate = rLock(invocationArguments);
        RedissonLock lock = new RedissonLock(delegate, Duration.ofSeconds(30), true);

        assertTrue(lock.tryLock(5, TimeUnit.SECONDS));

        assertEquals(
                Arrays.asList(5L, -1L, TimeUnit.SECONDS),
                Arrays.asList(invocationArguments.get())
        );
    }

    @Test
    void shouldUseExplicitLeaseTimeWhenAutoRenewalIsDisabled() throws InterruptedException {
        AtomicReference<Object[]> invocationArguments = new AtomicReference<>();
        RLock delegate = rLock(invocationArguments);
        long waitTimeNanos = Duration.ofSeconds(5).toNanos();
        long leaseTimeNanos = Duration.ofSeconds(30).toNanos();
        RedissonLock lock = new RedissonLock(delegate, Duration.ofSeconds(30), false);

        assertTrue(lock.tryLock(5, TimeUnit.SECONDS));

        assertEquals(
                Arrays.asList(waitTimeNanos, leaseTimeNanos, TimeUnit.NANOSECONDS),
                Arrays.asList(invocationArguments.get())
        );
    }

    @Test
    void shouldPreserveTheInterruptFlagWhenImmediateAcquisitionIsInterrupted() {
        RLock delegate = (RLock) Proxy.newProxyInstance(RLock.class.getClassLoader(),
                new Class<?>[]{RLock.class}, (proxy, method, arguments) -> {
                    throw new InterruptedException("interrupted");
                });
        try {
            assertFalse(new RedissonLock(delegate, Duration.ofSeconds(30), false).tryLock());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    private RLock rLock(AtomicReference<Object[]> invocationArguments) {
        return (RLock) Proxy.newProxyInstance(
                RLock.class.getClassLoader(),
                new Class<?>[]{RLock.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("tryLock")) {
                        invocationArguments.set(arguments);
                        return true;
                    }
                    return null;
                }
        );
    }
}
