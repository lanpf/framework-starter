package com.cloud.framework.starter.message.rabbitmq.reliability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cloud.framework.starter.message.rabbitmq.partitioned.PartitionedRabbitTopologyRegistry;
import com.cloud.framework.starter.message.rabbitmq.partitioned.support.PartitionedRabbitMessageSupport;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class RabbitMonitorTest {
    @Test
    void shouldKeepScheduledSamplingOptIn() {
        new ApplicationContextRunner().withUserConfiguration(RabbitMetricsConfiguration.class)
                .run(context -> assertThat(context).doesNotHaveBean("rabbitQueueSampling"));
    }

    @Test
    void shouldInvalidatePartialOrExpiredQueueSamplesAndRecover() {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        AmqpAdmin admin = mock(AmqpAdmin.class);
        PartitionedRabbitTopologyRegistry topology = mock(PartitionedRabbitTopologyRegistry.class);
        beans.registerSingleton("admin", admin);
        beans.registerSingleton("meters", meters);
        beans.registerSingleton("topology", topology);
        when(topology.destinations()).thenReturn(Set.of("orders"));
        when(topology.partitions("orders")).thenReturn(1);
        when(topology.deadLetterEnabled()).thenReturn(true);
        QueueInformation queue = mock(QueueInformation.class);
        when(queue.getMessageCount()).thenReturn(3);
        when(admin.getQueueInfo(PartitionedRabbitMessageSupport.queue("orders", 0))).thenReturn(queue);
        when(admin.getQueueInfo(PartitionedRabbitMessageSupport.deadLetterQueue("orders", 0)))
                .thenReturn(queue).thenReturn(null).thenReturn(queue);
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(100));
        RabbitMonitor monitor = new RabbitMonitor(beans.getBeanProvider(MeterRegistry.class),
                beans.getBeanProvider(ObservationRegistry.class), beans.getBeanProvider(AmqpAdmin.class),
                beans.getBeanProvider(PartitionedRabbitTopologyRegistry.class), clock, Duration.ofSeconds(10));
        assertThat(monitor.refresh()).isTrue();
        assertThat(meters.get("framework.rabbitmq.ready").gauge().value()).isEqualTo(3);
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(102));
        assertThat(monitor.refresh()).isFalse();
        assertInvalid(meters);
        assertThat(meters.get("framework.rabbitmq.sample.last.success.seconds").gauge().value()).isEqualTo(100);
        assertThat(meters.get("framework.rabbitmq.sample.last.seconds").gauge().value()).isEqualTo(102);
        assertThat(meters.get("framework.rabbitmq.sample.failures").counter().count()).isOne();
        assertThat(monitor.refresh()).isTrue();
        assertThat(meters.get("framework.rabbitmq.dead.letters").gauge().value()).isEqualTo(3);
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(112));
        assertInvalid(meters);
    }

    private void assertInvalid(SimpleMeterRegistry meters) {
        assertThat(meters.get("framework.rabbitmq.sample.valid").gauge().value()).isZero();
        assertThat(meters.get("framework.rabbitmq.ready").gauge().value()).isNaN();
        assertThat(meters.get("framework.rabbitmq.dead.letters").gauge().value()).isNaN();
    }
}
