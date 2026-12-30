package com.cloud.framework.starter.lock.redis.springintegration;

import com.cloud.framework.core.naming.ResourceNameResolver;
import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.lock.LockContext;
import com.cloud.framework.lock.LockProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.integration.support.locks.LockRegistry;

import java.util.concurrent.locks.Lock;

@RequiredArgsConstructor
public class SpringIntegrationLockProvider implements LockProvider {

    private final LockRegistry lockRegistry;
    private final ResourceNameResolver resourceNameResolver;

    @Override
    public Lock obtain(String... lockNames) {
        String key = resourceNameResolver.resolve(new LockContext(lockNames).lockNames());
        Require.state(key != null && !key.isBlank(), "Lock resolver must return a nonblank key.");
        Lock lock = lockRegistry.obtain(key);
        Require.state(lock != null, "Lock registry must return a lock.");
        return lock;
    }
}
