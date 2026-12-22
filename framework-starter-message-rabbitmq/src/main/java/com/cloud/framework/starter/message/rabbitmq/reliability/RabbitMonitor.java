package com.cloud.framework.starter.message.rabbitmq.reliability;

import com.cloud.framework.message.integration.IntegrationEventMessageHeaders;
import com.cloud.framework.starter.message.rabbitmq.partitioned.PartitionedRabbitTopologyRegistry;
import com.cloud.framework.starter.message.rabbitmq.partitioned.support.PartitionedRabbitMessageSupport;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import org.aopalliance.aop.Advice;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Correlation;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.config.AbstractRabbitListenerContainerFactory;
import org.springframework.beans.factory.ObjectProvider;

/** Optional telemetry for publisher callbacks and partitioned listeners. */
public final class RabbitMonitor implements MessagePostProcessor {
    private final ObjectProvider<MeterRegistry> registries;
    private final ObjectProvider<ObservationRegistry> observations;
    private final ObjectProvider<AmqpAdmin> admins;
    private final ObjectProvider<PartitionedRabbitTopologyRegistry> topologies;
    private final Clock clock;
    private final Duration maxAge;
    private volatile Sample sample;
    private volatile double lastSuccess = Double.NaN;
    private volatile double lastAttempt = Double.NaN;
    private boolean registered;

    private record Sample(Instant time, long ready, double deadLetters) {}

    RabbitMonitor(ObjectProvider<MeterRegistry> registries, ObjectProvider<ObservationRegistry> observations,
                  ObjectProvider<AmqpAdmin> admins, ObjectProvider<PartitionedRabbitTopologyRegistry> topologies,
                  Clock clock, Duration maxAge) {
        this.clock = clock;
        this.maxAge = maxAge;
        this.registries = registries;
        this.observations = observations;
        this.admins = admins;
        this.topologies = topologies;
    }

    void count(String outcome) {
        try {
            registries.ifUnique(meters -> meters.counter("framework.rabbitmq.publisher", "outcome", outcome).increment());
        } catch (RuntimeException unavailable) {
            // A failed exporter must never suppress a publisher callback.
        }
    }

    /** Sample ready messages outside the delivery path. Missing queues invalidate the whole sample. */
    public synchronized boolean refresh() {
        MeterRegistry meters = null;
        try {
            meters = registries.getIfUnique();
            if (meters != null) {
                register(meters);
                lastAttempt = clock.instant().getEpochSecond();
                AmqpAdmin admin = admins.getIfUnique();
                PartitionedRabbitTopologyRegistry topology = topologies.getIfUnique();
                if (admin != null && topology != null && !topology.destinations().isEmpty()) {
                    Sample next = sample(admin, topology);
                    sample = next;
                    lastSuccess = next.time().getEpochSecond();
                    return true;
                }
            }
        } catch (RuntimeException unavailable) {
            // Never report a partial sum as a drained queue.
        }
        sample = null;
        if (meters != null) {
            try {
                meters.counter("framework.rabbitmq.sample.failures").increment();
            } catch (RuntimeException unavailable) {
                // Keep the scheduler alive when the metrics backend fails.
            }
        }
        return false;
    }

    private void register(MeterRegistry meters) {
        if (!registered) {
            meters.gauge("framework.rabbitmq.ready", this, monitor -> monitor.depth(false));
            meters.gauge("framework.rabbitmq.dead.letters", this, monitor -> monitor.depth(true));
            meters.gauge("framework.rabbitmq.sample.valid", this, monitor -> monitor.current() == null ? 0 : 1);
            meters.gauge("framework.rabbitmq.sample.last.seconds", this, monitor -> monitor.lastAttempt);
            meters.gauge("framework.rabbitmq.sample.last.success.seconds", this, monitor -> monitor.lastSuccess);
            registered = true;
        }
    }

    private Sample current() {
        Sample value = sample;
        if (value == null) {
            return null;
        }
        Duration age = Duration.between(value.time(), clock.instant());
        return age.isNegative() || age.compareTo(maxAge) >= 0 ? null : value;
    }

    private double depth(boolean dead) {
        Sample value = current();
        if (value == null) {
            return Double.NaN;
        }
        return dead ? value.deadLetters() : value.ready();
    }

    private Sample sample(AmqpAdmin admin, PartitionedRabbitTopologyRegistry topology) {
        long messages = 0;
        long dead = 0;
        for (String destination : topology.destinations()) {
            int partitions = topology.partitions(destination);
            for (int index = 0; index < partitions; index++) {
                messages += depth(admin, PartitionedRabbitMessageSupport.queue(destination, index));
                if (topology.deadLetterEnabled()) {
                    dead += depth(admin, PartitionedRabbitMessageSupport.deadLetterQueue(destination, index));
                }
            }
        }
        return new Sample(clock.instant(), messages, topology.deadLetterEnabled() ? dead : Double.NaN);
    }

    private long depth(AmqpAdmin admin, String queue) {
        QueueInformation info = admin.getQueueInfo(queue);
        if (info == null) {
            throw new IllegalStateException("Queue sample unavailable");
        }
        return info.getMessageCount();
    }

    void observe(String name, Runnable send) {
        try (RabbitObservation operation = RabbitObservation.open(observations, name)) {
            try {
                send.run();
            } catch (RuntimeException | Error failure) {
                operation.failed(failure);
                throw failure;
            }
        }
    }

    /** Append inside the existing retry chain, preserving the application's advice. */
    public void observeListener(AbstractRabbitListenerContainerFactory<?> factory) {
        Advice[] existing = factory.getAdviceChain();
        Advice[] chain = existing == null ? new Advice[1] : Arrays.copyOf(existing, existing.length + 1);
        chain[chain.length - 1] = (MethodInterceptor) this::invokeListener;
        factory.setAdviceChain(chain);
    }

    private Object invokeListener(MethodInvocation invocation) throws Throwable {
        Observation observation = null;
        Observation.Scope scope = null;
        Throwable error = null;
        try {
            for (Object argument : invocation.getArguments()) {
                if (argument instanceof Message message) {
                    observation = event(message, "receive", message.getMessageProperties().getReceivedExchange());
                    if (observation != null) {
                        observation.start();
                        scope = observation.openScope();
                    }
                    break;
                }
            }
        } catch (RuntimeException unavailable) {
            // Invoke the listener exactly once even if observation initialization fails.
        }
        try {
            return invocation.proceed();
        } catch (Throwable failure) {
            error = failure;
            throw failure;
        } finally {
            RabbitObservation.finish(observation, scope, error);
        }
    }

    @Override
    public Message postProcessMessage(Message message) {
        return postProcessMessage(message, null, null, null);
    }

    @Override
    public Message postProcessMessage(Message message, Correlation correlation, String exchange, String routingKey) {
        try {
            Observation observation = event(message, "send", exchange);
            if (observation != null) {
                RabbitObservation.attach(observation.getObservationRegistry(), observation);
            }
        } catch (RuntimeException unavailable) {
            // Preserve the message and broker confirmation.
        }
        return message;
    }

    private Observation event(Message message, String direction, String exchange) {
        Object event = message.getMessageProperties().getHeader(IntegrationEventMessageHeaders.EVENT_ID);
        if (!(event instanceof String id)) {
            return null;
        }
        ObservationRegistry registry = observations.getIfUnique();
        if (registry == null || registry.isNoop()) {
            return null;
        }
        Observation observation = Observation.createNotStarted("framework.rabbitmq.event", registry)
                .lowCardinalityKeyValue("direction", direction)
                .highCardinalityKeyValue("event.id", digest(id));
        Object aggregate = message.getMessageProperties().getHeader(IntegrationEventMessageHeaders.AGGREGATE_ID);
        if (aggregate instanceof String value) {
            observation.highCardinalityKeyValue("aggregate.id", digest(value));
        }
        if (exchange != null) {
            observation.highCardinalityKeyValue("exchange", digest(exchange));
        }
        return observation;
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
