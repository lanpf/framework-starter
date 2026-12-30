package com.cloud.framework.starter.lock.redis.redisson;

import com.cloud.framework.core.naming.ResourceNameResolver;
import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.lock.LockContext;
import com.cloud.framework.lock.LockProvider;
import com.cloud.framework.starter.lock.redis.RedisLockProperties;
import lombok.RequiredArgsConstructor;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

import java.util.concurrent.locks.Lock;

@RequiredArgsConstructor
public class RedissonLockProvider implements LockProvider {

    private final RedissonClient redissonClient;
    private final ResourceNameResolver resourceNameResolver;
    private final RedisLockProperties properties;

    @Override
    public Lock obtain(String... lockNames) {
        String key = resourceNameResolver.resolve(new LockContext(lockNames).lockNames());
        Require.state(key != null && !key.isBlank(), "Lock resolver must return a nonblank key.");
        RLock lock = redissonClient.getLock(key);
        Require.state(lock != null, "Redisson must return a lock.");
        return new RedissonLock(
                lock,
                properties.getLeaseTime(),
                properties.isAutoRenewal()
        );
    }
}
