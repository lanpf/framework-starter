package com.cloud.framework.starter.message.rabbitmq.reliability;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.message.error.MessageError;
import com.cloud.framework.starter.message.rabbitmq.RabbitMessageProperties;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

public class RabbitPublisherConfirm {
    private final boolean confirmed;
    private final long confirmTimeoutMillis;

    private final RabbitMonitor monitor;

    public RabbitPublisherConfirm(RabbitMessageProperties properties) {
        this(properties, null);
    }

    public RabbitPublisherConfirm(RabbitMessageProperties properties, RabbitMonitor monitor) {
        // Freeze the mode and timeout together at startup.
        this.confirmed = properties.getProducer().getReliabilityMode()
                == RabbitMessageProperties.ProducerReliabilityMode.PUBLISHER_CONFIRM;
        Duration timeout = properties.getProducer().getConfirmTimeout();
        try {
            this.confirmTimeoutMillis = timeout.toMillis();
        } catch (ArithmeticException overflow) {
            throw FrameworkException.configurationInvalid(
                    "framework.rabbitmq.producer.confirm-timeout must fit in milliseconds.", overflow);
        }
        this.monitor = monitor;
    }

    private void observe(String name, Runnable send) {
        if (monitor == null) {
            send.run();
        } else {
            monitor.observe(name, send);
        }
    }

    public void requireConfirmation() {
        Require.state(confirmed, () -> FrameworkException.configurationInvalid(
                "RabbitMQ confirmed sending requires publisher-confirm reliability mode."));
    }

    public void send(
            Runnable nativeSender,
            Consumer<CorrelationData> confirmSender
    ) {
        Require.notNull(nativeSender, "Rabbit native sender must not be null.");
        Require.notNull(confirmSender, "Rabbit confirm sender must not be null.");
        if (!confirmed) {
            observe("framework.rabbitmq.publish", nativeSender);
            return;
        }

        publishConfirmed(confirmSender);
    }

    public void sendConfirmed(Consumer<CorrelationData> confirmSender) {
        Require.notNull(confirmSender, "Rabbit confirm sender must not be null.");
        requireConfirmation();
        publishConfirmed(confirmSender);
    }

    private void publishConfirmed(Consumer<CorrelationData> confirmSender) {
        observe("framework.rabbitmq.publish", () -> {
            CorrelationData correlationData = new CorrelationData();
            confirmSender.accept(correlationData);
            observe("framework.rabbitmq.confirm", () -> await(correlationData));
        });
    }

    public void sendBatch(
            RabbitTemplate rabbitTemplate,
            Function<RabbitOperations, List<CorrelationData>> confirmSender
    ) {
        requireConfirmation();
        Require.notNull(rabbitTemplate, "Rabbit template must not be null.");
        Require.notNull(confirmSender, "Rabbit batch confirm sender must not be null.");
        observe("framework.rabbitmq.publish", () -> rabbitTemplate.invoke(operations -> {
            List<CorrelationData> correlationDataList = confirmSender.apply(operations);
            observe("framework.rabbitmq.confirm", () -> awaitAll(correlationDataList));
            return null;
        }));
    }

    private void await(CorrelationData correlationData) {
        try {
            CorrelationData.Confirm confirm = correlationData.getFuture().get(confirmTimeoutMillis, TimeUnit.MILLISECONDS);
            verify(correlationData, confirm);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new FrameworkException(
                    MessageError.SEND_CONFIRMATION_INTERRUPTED,
                    "Interrupted while waiting for Rabbit publisher confirm.",
                    ex
            );
        } catch (TimeoutException ex) {
            throw new FrameworkException(
                    MessageError.SEND_CONFIRMATION_TIMEOUT,
                    "Rabbit publisher confirm timed out after " + confirmTimeoutMillis + " ms.",
                    ex
            );
        } catch (ExecutionException | CancellationException ex) {
            throw new FrameworkException(
                    MessageError.SEND_CONFIRMATION_FAILED,
                    "Failed to wait for Rabbit publisher confirm.",
                    ex
            );
        }
    }

    private void awaitAll(List<CorrelationData> correlationDataList) {
        Require.state(correlationDataList != null && !correlationDataList.isEmpty(),
                "Rabbit batch confirm sender must return a non-empty list of correlations.");
        Require.noNulls(correlationDataList, () -> FrameworkException.illegalState(
                "Rabbit batch confirm sender must not return null correlations."));
        CompletableFuture<?>[] futures = correlationDataList.stream()
                .map(CorrelationData::getFuture)
                .toArray(CompletableFuture[]::new);
        try {
            CompletableFuture.allOf(futures).get(confirmTimeoutMillis, TimeUnit.MILLISECONDS);
            correlationDataList.forEach(correlationData ->
                    verify(correlationData, correlationData.getFuture().join())
            );
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new FrameworkException(
                    MessageError.SEND_CONFIRMATION_INTERRUPTED,
                    "Interrupted while waiting for Rabbit batch publisher confirms.",
                    ex
            );
        } catch (TimeoutException ex) {
            throw new FrameworkException(
                    MessageError.SEND_CONFIRMATION_TIMEOUT,
                    "Rabbit batch publisher confirms timed out after " + confirmTimeoutMillis + " ms.",
                    ex
            );
        } catch (ExecutionException | CancellationException ex) {
            throw new FrameworkException(
                    MessageError.SEND_CONFIRMATION_FAILED,
                    "Failed to wait for Rabbit batch publisher confirms.",
                    ex
            );
        }
    }

    private void verify(CorrelationData correlationData, CorrelationData.Confirm confirm) {
        ReturnedMessage returnedMessage = correlationData.getReturned();
        if (returnedMessage != null) {
            throw new FrameworkException(
                    MessageError.MESSAGE_UNROUTABLE,
                    "Rabbit message was returned. replyCode=" + returnedMessage.getReplyCode()
            );
        }
        Require.notNull(confirm, () -> new FrameworkException(
                MessageError.SEND_CONFIRMATION_FAILED, "Rabbit publisher confirm result must not be null."
        ));
        if (!confirm.isAck()) {
            throw new FrameworkException(
                    MessageError.SEND_CONFIRMATION_FAILED,
                    "Rabbit publisher confirm failed with a nack."
            );
        }
    }
}
