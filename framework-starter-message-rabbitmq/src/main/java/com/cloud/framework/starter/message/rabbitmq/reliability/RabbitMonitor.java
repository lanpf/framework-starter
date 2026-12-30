package com.cloud.framework.starter.message.rabbitmq.reliability;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.message.integration.IntegrationEventMessageHeaders;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import org.aopalliance.aop.Advice;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.amqp.core.Correlation;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.rabbit.config.AbstractRabbitListenerContainerFactory;
import org.springframework.beans.factory.ObjectProvider;

/** Optional telemetry for publisher callbacks and partitioned listeners. */
public final class RabbitMonitor implements MessagePostProcessor {
    private final ObjectProvider<MeterRegistry> registries;
    private final ObjectProvider<ObservationRegistry> observations;

    RabbitMonitor(ObjectProvider<MeterRegistry> registries, ObjectProvider<ObservationRegistry> observations) {
        this.registries = registries;
        this.observations = observations;
    }

    void count(String outcome) {
        try {
            registries.ifUnique(meters -> meters.counter("framework.rabbitmq.publisher", "outcome", outcome).increment());
        } catch (RuntimeException unavailable) {
            // A failed exporter must never suppress a publisher callback.
        }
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
            throw FrameworkException.dependencyMissing("RabbitMQ telemetry requires a SHA-256 provider.", unavailable);
        }
    }
}
