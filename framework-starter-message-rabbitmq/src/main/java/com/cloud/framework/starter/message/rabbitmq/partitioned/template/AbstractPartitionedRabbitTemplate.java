package com.cloud.framework.starter.message.rabbitmq.partitioned.template;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.starter.message.rabbitmq.partitioned.PartitionedRabbitTopologyRegistry;
import com.cloud.framework.starter.message.rabbitmq.partitioned.support.PartitionedRabbitMessageSupport;
import com.cloud.framework.starter.message.rabbitmq.reliability.RabbitPublisherConfirm;
import com.cloud.framework.starter.message.rabbitmq.topology.RabbitRoute;
import lombok.RequiredArgsConstructor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.validation.annotation.Validated;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

@Validated
@RequiredArgsConstructor
public abstract class AbstractPartitionedRabbitTemplate implements PartitionedRabbitTemplate {
    private final RabbitTemplate rabbitTemplate;

    private final RabbitPublisherConfirm publisherConfirm;

    protected final PartitionedRabbitTopologyRegistry topologyRegistry;

    protected abstract RabbitRoute route(String destination, Object partitionArg);

    @Override
    public void send(String destination, Message message, Object partitionArg) {
        validateDestination(destination);
        RabbitRoute route = route(destination, partitionArg);
        PartitionedRabbitMessageSupport.setPartitionHeader(message, partitionArg);
        requireMandatory(message);
        publisherConfirm.sendConfirmed(
                correlationData -> this.rabbitTemplate.send(
                        route.exchange(),
                        route.routingKey(),
                        message,
                        correlationData
                )
        );
    }

    @Override
    public void sendBatch(
            String destination,
            List<Message> messages,
            Object partitionArg
    ) {
        validateDestination(destination);
        RabbitRoute route = route(destination, partitionArg);
        messages.forEach(message -> {
            PartitionedRabbitMessageSupport.setPartitionHeader(message, partitionArg);
            requireMandatory(message);
        });
        this.publisherConfirm.sendBatch(this.rabbitTemplate, operations -> {
            List<CorrelationData> correlationDataList = new ArrayList<>(messages.size());
            messages.forEach(message -> {
                CorrelationData correlationData = new CorrelationData();
                correlationDataList.add(correlationData);
                operations.send(
                        route.exchange(),
                        route.routingKey(),
                        message,
                        correlationData
                );
            });
            return correlationDataList;
        });
    }

    @Override
    public <T> void convertAndSend(
            String destination,
            T source,
            Function<? super T, ?> payloadSupplier,
            Function<? super T, Map<String, Object>> headersSupplier,
            Function<? super T, ?> partitionArgSupplier) {
        validateDestination(destination);
        PreparedSend item = prepare(destination, source, payloadSupplier, headersSupplier, partitionArgSupplier);
        requireMandatory(item.message());
        publisherConfirm.sendConfirmed(
                correlation -> rabbitTemplate.send(item.route().exchange(), item.route().routingKey(),
                        item.message(), correlation)
        );
    }

    @Override
    public <T> void convertAndSendBatch(
            String destination,
            List<T> sources,
            Function<? super T, ?> payloadSupplier,
            Function<? super T, Map<String, Object>> headersSupplier,
            Function<? super T, ?> partitionArgSupplier) {
        validateDestination(destination);
        List<PreparedSend> batch = sources.stream()
                .map(source -> prepare(destination, source, payloadSupplier, headersSupplier, partitionArgSupplier))
                .toList();
        batch.forEach(item -> requireMandatory(item.message()));
        publisherConfirm.sendBatch(rabbitTemplate, operations -> {
            List<CorrelationData> confirmations = new ArrayList<>(batch.size());
            batch.forEach(item -> {
                CorrelationData correlation = new CorrelationData();
                confirmations.add(correlation);
                operations.send(item.route().exchange(), item.route().routingKey(), item.message(), correlation);
            });
            return confirmations;
        });
    }

    private <T> PreparedSend prepare(
            String destination,
            T source,
            Function<? super T, ?> payloadSupplier,
            Function<? super T, Map<String, Object>> headersSupplier,
            Function<? super T, ?> partitionArgSupplier) {
        Object payload = Require.notNull(payloadSupplier.apply(source), "Rabbit payload must not be null.");
        Object partitionArg = partitionArgSupplier.apply(source);
        MessagePostProcessor processor = PartitionedRabbitMessageSupport.partitionHeaderPostProcessor(
                headersSupplier.apply(source), partitionArg);
        RabbitRoute route = route(destination, partitionArg);
        Message message = processor.postProcessMessage(convert(payload));
        if (payload instanceof byte[]) {
            PartitionedRabbitMessageSupport.applyBinaryProperties(message.getMessageProperties());
        }
        return new PreparedSend(route, message);
    }

    private void requireMandatory(Message message) {
        Require.state(Boolean.TRUE.equals(rabbitTemplate.isMandatoryFor(message)),
                () -> FrameworkException.configurationInvalid("Partitioned RabbitMQ sends require mandatory routing."));
    }

    private Message convert(Object payload) {
        if (payload instanceof byte[] bytes) {
            return new Message(bytes.clone());
        }
        if (payload instanceof Message message) {
            return MessageBuilder.fromClonedMessage(message).build();
        }
        return rabbitTemplate.getMessageConverter().toMessage(payload, new MessageProperties());
    }

    private record PreparedSend(RabbitRoute route, Message message) {}

    private void validateDestination(String destination) {
        if (!this.topologyRegistry.destinations().contains(destination)) {
            throw FrameworkException.configurationInvalid(
                    "Rabbit partitioned message destination is not configured: " + destination
            );
        }
    }
}
