package com.cloud.framework.starter.message.rabbitmq.topology;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.message.rabbitmq.delayed.DelayedRabbitTopologyRegistry;
import com.cloud.framework.starter.message.rabbitmq.delayed.topology.BinaryDelayedRabbitTopologyDeclarer;
import com.cloud.framework.starter.message.rabbitmq.partitioned.PartitionedRabbitTopologyRegistry;
import com.cloud.framework.starter.message.rabbitmq.partitioned.topology.SelectorPartitionedRabbitTopologyDeclarer;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RabbitTopologyInitializerTest {

    @Test
    void shouldValidateWholeSnapshotBeforeAnyDeclarationAndAllowCorrection() {
        for (String invalid : Arrays.asList(null, "", " ", "bad.#", "a*b")) {
            Set<String> destinations = new LinkedHashSet<>(Arrays.asList("orders", invalid));
            RabbitTopologyDeclarer declarer = mock(RabbitTopologyDeclarer.class);
            RabbitTopologyInitializer initializer = new RabbitTopologyInitializer(() -> destinations, declarer);
            assertThatThrownBy(initializer::initialize).isInstanceOf(FrameworkException.class)
                    .hasFieldOrPropertyWithValue("errorCode", "100004");
            verifyNoInteractions(declarer);
            destinations.remove(invalid);
            initializer.initialize();
            verify(declarer).initialize();
            verify(declarer).declare("orders");
        }
    }

    @Test
    void shouldRejectInvalidDestinationsOnUnproxiedBuiltins() {
        AmqpAdmin admin = mock(AmqpAdmin.class);
        var partitioned = new SelectorPartitionedRabbitTopologyDeclarer(admin, mock(PartitionedRabbitTopologyRegistry.class));
        var delayed = new BinaryDelayedRabbitTopologyDeclarer(admin, mock(DelayedRabbitTopologyRegistry.class));
        for (String invalid : Arrays.asList(null, " ", "bad.#", "a*b")) {
            assertThatThrownBy(() -> partitioned.declare(invalid)).isInstanceOf(FrameworkException.class)
                    .hasFieldOrPropertyWithValue("errorCode", "100004");
            assertThatThrownBy(() -> delayed.declare(invalid)).isInstanceOf(FrameworkException.class)
                    .hasFieldOrPropertyWithValue("errorCode", "100004");
        }
        verifyNoInteractions(admin);
    }

    @Test
    void shouldSkipTopologyWithoutDestinations() {
        RabbitTopologyRegistry registry = mock(RabbitTopologyRegistry.class);
        RabbitTopologyDeclarer declarer = mock(RabbitTopologyDeclarer.class);
        when(registry.destinations()).thenReturn(Set.of());

        new RabbitTopologyInitializer(registry, declarer).initialize();

        verify(declarer, never()).initialize();
    }

    @Test
    void shouldInitializeConfiguredTopologyOnlyOnce() {
        RabbitTopologyRegistry registry = mock(RabbitTopologyRegistry.class);
        RabbitTopologyDeclarer declarer = mock(RabbitTopologyDeclarer.class);
        when(registry.destinations()).thenReturn(Set.of("orders"));
        RabbitTopologyInitializer initializer = new RabbitTopologyInitializer(registry, declarer);

        initializer.initialize();
        initializer.initialize();

        verify(declarer, times(1)).initialize();
        verify(declarer, times(1)).declare("orders");
    }

    @Test
    void shouldRetryOnlyAfterFailedDeclarationAndShareSuccess() {
        var declarer = mock(RabbitTopologyDeclarer.class);
        var failure = new IllegalStateException("offline");
        doThrow(failure).doNothing().when(declarer).declare("orders");
        var initializer = new RabbitTopologyInitializer(() -> Set.of("orders"), declarer);

        assertThatThrownBy(initializer::initialize).isSameAs(failure);
        initializer.afterSingletonsInstantiated();
        initializer.initialize();
        verify(declarer, times(2)).initialize();
        verify(declarer, times(2)).declare("orders");
    }

    @Test
    void shouldRejectRecursiveDeclarationAndPermitAnotherAttempt() {
        var reference = new AtomicReference<RabbitTopologyInitializer>();
        var initializer = new RabbitTopologyInitializer(() -> Set.of("orders"), destination -> {
            RabbitTopologyInitializer current = reference.getAndSet(null);
            if (current != null) {
                current.initialize();
            }
        });
        reference.set(initializer);
        assertThatThrownBy(initializer::initialize)
                .hasMessageContaining("Recursive")
                .isInstanceOfSatisfying(FrameworkException.class,
                        failure -> assertThat(failure.getErrorCode()).isEqualTo("100002"));
        initializer.initialize();
    }

    @Test
    void shouldPreserveInterruptedWaiterWithoutCancellingDeclaration() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var declarer = mock(RabbitTopologyDeclarer.class);
        doAnswer(call -> {
            entered.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(declarer).declare("orders");
        var initializer = new RabbitTopologyInitializer(() -> Set.of("orders"), declarer);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var owner = pool.submit(initializer::initialize);
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.currentThread().interrupt();
            try {
                assertThatThrownBy(initializer::initialize)
                        .hasCauseInstanceOf(InterruptedException.class)
                        .isInstanceOfSatisfying(FrameworkException.class,
                                failure -> assertThat(failure.getErrorCode()).isEqualTo("100002"));
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
            } finally {
                Thread.interrupted();
            }
            release.countDown();
            owner.get(5, TimeUnit.SECONDS);
            initializer.initialize();
            verify(declarer).declare("orders");
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void shouldWaitForDeclarationBeforeReturningToConcurrentCaller() throws Exception {
        var entered = new CountDownLatch(1);
        var waiting = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var declarer = mock(RabbitTopologyDeclarer.class);
        doAnswer(call -> {
            entered.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(declarer).declare("orders");
        var initializer = new RabbitTopologyInitializer(() -> Set.of("orders"), declarer);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(initializer::initialize);
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            var second = pool.submit(() -> {
                waiting.countDown();
                initializer.initialize();
            });
            assertThat(waiting.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> second.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
            verify(declarer).declare("orders");
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }
}
