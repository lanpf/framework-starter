package com.cloud.framework.starter.message.rabbitmq.partitioned.listener;

import com.cloud.framework.starter.message.rabbitmq.partitioned.PartitionedRabbitTopologyRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.listener.MessageListenerContainer;
import org.springframework.amqp.rabbit.listener.RabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpoint;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.messaging.converter.MessageConverter;
import org.springframework.messaging.converter.SimpleMessageConverter;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PartitionedRabbitListenerAnnotationBeanPostProcessorTest {

    @Test
    void shouldDistinguishInvalidDeclarationFromMissingListenerFactory() {
        var processor = processor(mock(RabbitListenerEndpointRegistry.class));
        class InvalidListener {
            @PartitionedRabbitListener(destination = " ")
            public void receive(String payload) {}
        }
        class MissingFactoryListener {
            @PartitionedRabbitListener(destination = "late", containerFactory = "missingFactory")
            public void receive(String payload) {}
        }
        assertThatThrownBy(() -> processor.postProcessAfterInitialization(new InvalidListener(), "invalid"))
                .hasFieldOrPropertyWithValue("errorCode", "100004");
        processor.postProcessAfterInitialization(new MissingFactoryListener(), "missing");
        assertThatThrownBy(processor::afterSingletonsInstantiated)
                .hasFieldOrPropertyWithValue("errorCode", "100003").hasMessageContaining("missingFactory");
    }

    @Test
    void shouldRegisterLateListenerOnceWhileStartupRegistrationIsBlocked() throws Exception {
        var beans = new DefaultListableBeanFactory();
        var registry = mock(RabbitListenerEndpointRegistry.class);
        var topology = mock(PartitionedRabbitTopologyRegistry.class);
        beans.registerSingleton("registry", registry);
        beans.registerSingleton("converter", new SimpleMessageConverter());
        beans.registerSingleton("topology", topology);
        beans.registerSingleton(PartitionedRabbitListenerAnnotationBeanPostProcessor.PARTITIONED_CONTAINER_FACTORY_BEAN_NAME,
                mock(RabbitListenerContainerFactory.class));
        var processor = new PartitionedRabbitListenerAnnotationBeanPostProcessor(
                beans.getBeanProvider(RabbitListenerEndpointRegistry.class),
                beans.getBeanProvider(MessageConverter.class), mock(), mock(),
                beans.getBeanProvider(PartitionedRabbitTopologyRegistry.class), mock());
        processor.setBeanFactory(beans);
        when(topology.partitions("early")).thenReturn(1);
        when(topology.partitions("late")).thenReturn(2);

        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var ids = new ConcurrentLinkedQueue<String>();
        doAnswer(call -> {
            RabbitListenerEndpoint endpoint = call.getArgument(0);
            ids.add(endpoint.getId());
            if ("first#receive:early.0".equals(endpoint.getId())) {
                entered.countDown();
                assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            }
            return null;
        }).when(registry).registerListenerContainer(any(), any(), eq(true));

        processor.postProcessAfterInitialization(new EarlyListener(), "first");
        var pool = Executors.newFixedThreadPool(2);
        try {
            var startup = pool.submit(processor::afterSingletonsInstantiated);
            if (!entered.await(5, TimeUnit.SECONDS)) {
                startup.get(1, TimeUnit.SECONDS);
                throw new AssertionError("Startup did not register the first endpoint " + ids);
            }
            pool.submit(() -> {
                processor.postProcessAfterInitialization(new LateListener(), "second");
                processor.postProcessAfterInitialization(new LateListener(), "duplicate");
            }).get(5, TimeUnit.SECONDS);
            assertThat(ids).containsExactlyInAnyOrder("first#receive:early.0", "second#receive:late.0", "second#receive:late.1");
            release.countDown();
            startup.get(5, TimeUnit.SECONDS);
            assertThat(ids).hasSize(3);
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void shouldResumeStartupAtFailedPartitionWithoutReplacingSuccessfulContainer() throws Exception {
        var first = container();
        var failed = container();
        var replacement = container();
        var error = new IllegalStateException("start failed");
        doThrow(error).when(failed).start();
        var registry = new RabbitListenerEndpointRegistry();
        var processor = processor(registry, first, failed, replacement);
        processor.postProcessAfterInitialization(new LateListener(), "listener");

        assertThatThrownBy(processor::afterSingletonsInstantiated).isSameAs(error);
        assertThat(registry.getListenerContainerIds()).containsExactly("listener#receive:late.0");
        verify(failed).stop();
        verify(failed).destroy();
        processor.afterSingletonsInstantiated();
        processor.afterSingletonsInstantiated();
        assertThat(registry.getListenerContainer("listener#receive:late.0")).isSameAs(first);
        assertThat(registry.getListenerContainer("listener#receive:late.1")).isSameAs(replacement);
        verify(first).start();
        verify(replacement).start();
    }

    @Test
    void shouldReleaseLateBeanAndItsContainersBeforeRecreation() throws Exception {
        var first = container();
        var failed = container();
        var error = new IllegalStateException("start failed");
        var cleanup = new IllegalStateException("stop failed");
        doThrow(error).when(failed).start();
        doThrow(error).when(first).stop();
        doThrow(cleanup).when(failed).stop();
        var registry = new RabbitListenerEndpointRegistry();
        var next = container();
        var last = container();
        var processor = processor(registry, first, failed, next, last);
        processor.afterSingletonsInstantiated();

        assertThatThrownBy(() -> processor.postProcessAfterInitialization(new LateListener(), "listener"))
                .isSameAs(error).hasSuppressedException(cleanup);
        assertThat(registry.getListenerContainerIds()).isEmpty();
        verify(first).stop();
        verify(first).destroy();
        verify(failed).destroy();
        processor.postProcessAfterInitialization(new LateListener(), "listener");
        assertThat(registry.getListenerContainer("listener#receive:late.0")).isSameAs(next);
        assertThat(registry.getListenerContainer("listener#receive:late.1")).isSameAs(last);
    }

    @Test
    void shouldPreserveAnExistingEndpointOwnedByAnotherRegistration() {
        var registry = new RabbitListenerEndpointRegistry();
        var processor = processor(registry, container(), container());
        processor.afterSingletonsInstantiated();
        var other = container();
        var endpoint = mock(RabbitListenerEndpoint.class);
        when(endpoint.getId()).thenReturn("listener#receive:late.0");
        registry.registerListenerContainer(endpoint, ignored -> other);
        assertThatThrownBy(() -> processor.postProcessAfterInitialization(new LateListener(), "listener"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(registry.getListenerContainer(endpoint.getId())).isSameAs(other);
        verify(other, never()).stop();
        registry.unregisterListenerContainer(endpoint.getId());
        processor.postProcessAfterInitialization(new LateListener(), "listener");
        assertThat(registry.getListenerContainerIds()).hasSize(2);
    }

    private PartitionedRabbitListenerAnnotationBeanPostProcessor processor(
            RabbitListenerEndpointRegistry registry, ManagedContainer... containers) {
        var beans = new DefaultListableBeanFactory();
        var topology = mock(PartitionedRabbitTopologyRegistry.class);
        when(topology.partitions("late")).thenReturn(2);
        var available = java.util.List.of(containers).iterator();
        RabbitListenerContainerFactory<ManagedContainer> factory = endpoint -> available.next();
        beans.registerSingleton("registry", registry);
        beans.registerSingleton("topology", topology);
        beans.registerSingleton(PartitionedRabbitListenerAnnotationBeanPostProcessor.PARTITIONED_CONTAINER_FACTORY_BEAN_NAME,
                factory);
        var processor = new PartitionedRabbitListenerAnnotationBeanPostProcessor(
                beans.getBeanProvider(RabbitListenerEndpointRegistry.class),
                beans.getBeanProvider(MessageConverter.class), mock(), mock(),
                beans.getBeanProvider(PartitionedRabbitTopologyRegistry.class), mock());
        processor.setBeanFactory(beans);
        return processor;
    }

    private ManagedContainer container() {
        var container = mock(ManagedContainer.class);
        when(container.isAutoStartup()).thenReturn(true);
        return container;
    }

    private interface ManagedContainer extends MessageListenerContainer, DisposableBean {}

    static class EarlyListener {
        @PartitionedRabbitListener(destination = "early")
        public void receive(String payload) {}
    }

    static class LateListener {
        @PartitionedRabbitListener(destination = "late")
        public void receive(String payload) {}
    }
}
