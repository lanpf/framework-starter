package com.cloud.framework.starter.message.rabbitmq.partitioned.template;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.message.rabbitmq.RabbitMessageProperties;
import com.cloud.framework.starter.message.rabbitmq.partitioned.PartitionedRabbitProperties;
import com.cloud.framework.starter.message.rabbitmq.partitioned.support.PartitionedRabbitMessageSupport;
import com.cloud.framework.starter.message.rabbitmq.reliability.RabbitPublisherConfirm;
import com.cloud.framework.starter.message.rabbitmq.topology.RabbitRoute;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validation;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.support.converter.SimpleMessageConverter;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.validation.beanvalidation.MethodValidationPostProcessor;

class AbstractPartitionedRabbitTemplateTest {
    private static RabbitTemplate mandatoryTemplate() {
        RabbitTemplate rabbit = mock(RabbitTemplate.class);
        when(rabbit.isMandatoryFor(any(Message.class))).thenReturn(true);
        return rabbit;
    }

    private static void acknowledge(RabbitTemplate rabbit) {
        doAnswer(call -> {
            CorrelationData data = call.getArgument(3);
            data.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbit).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
    }

    @Test
    void shouldRejectNonMandatoryLastMessageBeforeOpeningChannel() {
        RabbitTemplate rabbit = mandatoryTemplate();
        when(rabbit.isMandatoryFor(any(Message.class))).thenReturn(true, false);
        var template = new TestPartitionedRabbitTemplate(rabbit, new RabbitPublisherConfirm(confirmProperties()));
        assertThatThrownBy(() -> template.sendBatch("orders",
                List.of(new Message(new byte[0]), new Message(new byte[0])), "key"))
                .hasFieldOrPropertyWithValue("errorCode", "100004");
        verify(rabbit, never()).invoke(any());
    }

    @Test
    void shouldNeverFallBackToNativePartitionedSend() {
        RabbitTemplate rabbit = mandatoryTemplate();
        var template = new TestPartitionedRabbitTemplate(rabbit, new RabbitPublisherConfirm(new RabbitMessageProperties()));
        assertThatThrownBy(() -> template.send("orders", new Message(new byte[0]), "key"))
                .hasFieldOrPropertyWithValue("errorCode", "100004");
        verify(rabbit, never()).send(anyString(), anyString(), any(Message.class));
    }

    @Test
    void shouldSendPayloadBatchInOneChannelScopeWithPerPayloadRouting() {
        RabbitTemplate rabbitTemplate = mandatoryTemplate();
        RabbitOperations operations = mock(RabbitOperations.class);
        when(rabbitTemplate.invoke(any())).thenAnswer(invocation -> {
            RabbitOperations.OperationsCallback<?> callback = invocation.getArgument(0);
            return callback.doInRabbit(operations);
        });
        when(rabbitTemplate.getMessageConverter()).thenReturn(new SimpleMessageConverter());
        List<Message> messages = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        List<BatchPayload> calls = new ArrayList<>();
        doAnswer(invocation -> {
            assertThat(calls).hasSize(9);
            keys.add(invocation.getArgument(1));
            messages.add(invocation.getArgument(2));
            CorrelationData correlation = invocation.getArgument(3);
            correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(operations).send(eq("partitioned.x.orders"), anyString(), any(Message.class), any(CorrelationData.class));

        var template = new TestPartitionedRabbitTemplate(rabbitTemplate, new RabbitPublisherConfirm(confirmProperties()));
        BatchPayload first = new BatchPayload("first", "partition-a");
        BatchPayload second = new BatchPayload("second", "partition-b");
        template.convertAndSendBatch("orders", List.of(first, second, first),
                source -> { calls.add(source); return source.getName(); },
                source -> { calls.add(source); return Map.of("x-name", source.getName()); },
                source -> { calls.add(source); return source.getPartitionArg(); });

        verify(rabbitTemplate).invoke(any());
        assertThat(calls).containsExactly(first, first, first, second, second, second, first, first, first);
        assertThat(keys).containsExactly("partition-a", "partition-b", "partition-a");
        assertThat(messages).hasSize(3);
        assertThat(messages.get(1).getBody()).containsExactly("second".getBytes(StandardCharsets.UTF_8));
        assertThat(messages.get(1).getMessageProperties().getHeaders())
                .containsEntry("x-name", "second").containsEntry("x-partition-key", "partition-b");
    }

    @Test
    void shouldRejectLateExtractionOrConversionFailureBeforeOpeningChannel() {
        RabbitTemplate rabbit = mandatoryTemplate();
        when(rabbit.getMessageConverter()).thenReturn(new SimpleMessageConverter());
        var template = new TestPartitionedRabbitTemplate(rabbit, new RabbitPublisherConfirm(confirmProperties()));
        List<Integer> sources = List.of(1, 2);
        assertThatThrownBy(() -> template.convertAndSendBatch("orders", sources,
                n -> n == 1 ? "first" : null, n -> null, n -> n)).isInstanceOf(FrameworkException.class);
        assertThatThrownBy(() -> template.convertAndSendBatch("orders", sources,
                Object::toString, n -> null, n -> n == 1 ? "key" : null)).isInstanceOf(FrameworkException.class);
        assertThatThrownBy(() -> template.convertAndSendBatch("orders", sources,
                n -> n == 1 ? "first" : new Object(), n -> null, n -> n)).isInstanceOf(IllegalArgumentException.class);
        var failure = new IllegalStateException("supplier");
        assertThatThrownBy(() -> template.convertAndSendBatch("orders", sources,
                Object::toString, n -> {
                    if (n == 2) {
                        throw failure;
                    }
                    return null;
                }, n -> n)).isSameAs(failure);
        verify(rabbit, never()).invoke(any());
    }

    @Test
    void shouldSendSingleExtractedBodyWithoutCustomHeaders() {
        RabbitTemplate rabbit = mandatoryTemplate();
        when(rabbit.getMessageConverter()).thenReturn(new SimpleMessageConverter());
        acknowledge(rabbit);
        var template = new TestPartitionedRabbitTemplate(rabbit, new RabbitPublisherConfirm(confirmProperties()));
        var source = new BatchPayload("body", "a");
        template.convertAndSend("orders", source, BatchPayload::getName, value -> null, BatchPayload::getPartitionArg);
        var sent = ArgumentCaptor.forClass(Message.class);
        verify(rabbit).send(eq("partitioned.x.orders"), eq("a"), sent.capture(), any(CorrelationData.class));
        assertThat(sent.getValue().getBody()).containsExactly("body".getBytes(StandardCharsets.UTF_8));
        assertThat(sent.getValue().getMessageProperties().getHeaders()).containsEntry("x-partition-key", "a");
    }

    @Test
    void shouldPromoteDeclaredBinaryPropertiesWithoutMutatingInputs() {
        RabbitTemplate rabbit = mandatoryTemplate();
        acknowledge(rabbit);
        var template = new TestPartitionedRabbitTemplate(rabbit, new RabbitPublisherConfirm(confirmProperties()));
        var headers = Map.<String, Object>of("content-type", "application/cbor", "content-encoding", "gzip",
                "x-custom", "kept", "x-partition-key", "ignored");
        byte[] bytes = {0, -1, 2};
        template.convertAndSend("orders", "a", key -> bytes, key -> headers, key -> key);
        bytes[0] = 1;
        var sent = ArgumentCaptor.forClass(Message.class);
        verify(rabbit).send(eq("partitioned.x.orders"), eq("a"), sent.capture(), any(CorrelationData.class));
        assertThat(sent.getValue().getBody()).containsExactly(0, -1, 2);
        var properties = sent.getValue().getMessageProperties();
        assertThat(properties.getContentType()).isEqualTo("application/cbor");
        assertThat(properties.getContentEncoding()).isEqualTo("gzip");
        assertThat(properties.getHeaders()).containsOnly(Map.entry("x-custom", "kept"), Map.entry("x-partition-key", "a"));
        assertThat(headers).containsEntry("x-partition-key", "ignored").hasSize(4);
    }

    @Test
    void shouldRejectInvalidLastBinaryPropertyBeforeAnySend() {
        RabbitTemplate rabbit = mandatoryTemplate();
        var template = new TestPartitionedRabbitTemplate(rabbit, new RabbitPublisherConfirm(confirmProperties()));
        for (String name : List.of("content-type", "content-encoding")) {
            for (Object value : Arrays.asList(null, " ", 42, "é".repeat(128))) {
                assertThatThrownBy(() -> template.convertAndSendBatch("orders", List.of("a", "b"),
                        key -> new byte[]{1}, key -> key.equals("a") ? null : java.util.Collections.singletonMap(name, value),
                        key -> key)).isInstanceOf(FrameworkException.class).hasMessageContaining(name);
            }
        }
        verifyNoInteractions(rabbit);
    }

    @Test
    void shouldKeepSourceMessageUnchangedWhenReusedAcrossKeys() {
        RabbitTemplate rabbit = mandatoryTemplate();
        acknowledge(rabbit);
        var template = new TestPartitionedRabbitTemplate(rabbit, new RabbitPublisherConfirm(confirmProperties()));
        Message original = new Message(new byte[]{1, 2});
        template.convertAndSend("orders", "a", key -> original, key -> Map.of("x-key", key), key -> key);
        template.convertAndSend("orders", "b", key -> original, key -> Map.of("x-key", key), key -> key);
        var sent = ArgumentCaptor.forClass(Message.class);
        verify(rabbit).send(eq("partitioned.x.orders"), eq("a"), sent.capture(), any(CorrelationData.class));
        assertThat(sent.getValue().getMessageProperties().getHeaders())
                .containsEntry("x-key", "a").containsEntry("x-partition-key", "a");
        assertThat(original.getMessageProperties().getHeaders()).isEmpty();
    }

    @Test
    void shouldRejectNullSupplierResultsBeforeSending() {
        RabbitTemplate rabbit = mandatoryTemplate();
        var template = new TestPartitionedRabbitTemplate(rabbit, new RabbitPublisherConfirm(confirmProperties()));
        assertThatThrownBy(() -> template.convertAndSend("orders", 1, n -> null, n -> null, n -> n))
                .isInstanceOf(FrameworkException.class).hasMessageContaining("payload");
        assertThatThrownBy(() -> template.convertAndSend("orders", 1, n -> n, n -> null, n -> null))
                .isInstanceOf(FrameworkException.class).hasFieldOrPropertyWithValue("errorCode", "100001");
        assertThatThrownBy(() -> template.convertAndSend("unknown", 1, n -> n))
                .isInstanceOf(FrameworkException.class).hasMessageContaining("not configured")
                .hasFieldOrPropertyWithValue("errorCode", "100004");
        verifyNoInteractions(rabbit);
    }

    @Test
    void shouldValidateArgumentsThroughTheManagedTemplateBeforeExtraction() {
        RabbitTemplate rabbit = mandatoryTemplate();
        try (var factory = Validation.byDefaultProvider().configure()
                .messageInterpolator(new ParameterMessageInterpolator()).buildValidatorFactory();
             var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(MethodValidationPostProcessor.class, () -> {
                var processor = new MethodValidationPostProcessor();
                processor.setValidator(factory.getValidator());
                return processor;
            });
            context.registerBean(TestPartitionedRabbitTemplate.class,
                    () -> new TestPartitionedRabbitTemplate(rabbit, new RabbitPublisherConfirm(confirmProperties())));
            context.refresh();
            var template = context.getBean(PartitionedRabbitTemplate.class);
            assertInvalid(() -> template.convertAndSend(" ", 1, n -> n));
            assertInvalid(() -> template.convertAndSend("orders", null, n -> n));
            assertInvalid(() -> template.convertAndSend("orders", 1, null, n -> null, n -> n));
            assertInvalid(() -> template.convertAndSendBatch("orders", List.of(1), n -> n, null, n -> n));
            assertInvalid(() -> template.convertAndSendBatch("orders", List.of(1), n -> n, n -> null, null));
            assertInvalid(() -> template.convertAndSendBatch("orders", List.of(), n -> n));
            assertInvalid(() -> template.convertAndSendBatch("orders", Arrays.asList(1, null),
                    n -> { throw new AssertionError("Unexpected extraction"); }, n -> null, n -> n));
            assertInvalid(() -> template.send("orders", null, "key"));
            assertInvalid(() -> template.sendBatch("orders", List.of(), "key"));
            assertInvalid(() -> template.sendBatch("orders", Arrays.asList(new Message(new byte[0]), null), "key"));
            verifyNoInteractions(rabbit);
        }
    }

    private static void assertInvalid(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOf(ConstraintViolationException.class);
    }

    @Test
    void shouldRejectLateMissingPartitionKeyBeforeOpeningBatchChannel() {
        RabbitTemplate rabbitTemplate = mandatoryTemplate();
        TestPartitionedRabbitTemplate template = new TestPartitionedRabbitTemplate(
                rabbitTemplate, new RabbitPublisherConfirm(confirmProperties()));

        when(rabbitTemplate.getMessageConverter()).thenReturn(new SimpleMessageConverter());
        assertThatThrownBy(() -> template.convertAndSendBatch(
                "orders", List.of(1, 2), value -> null, value -> value == 1 ? "first" : Map.of()))
                .isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", "100001");
        verify(rabbitTemplate, never()).invoke(any());
    }

    private RabbitMessageProperties confirmProperties() {
        RabbitMessageProperties properties = new RabbitMessageProperties();
        properties.getProducer().setReliabilityMode(
                RabbitMessageProperties.ProducerReliabilityMode.PUBLISHER_CONFIRM
        );
        return properties;
    }

    private static class TestPartitionedRabbitTemplate extends AbstractPartitionedRabbitTemplate {
        TestPartitionedRabbitTemplate(RabbitTemplate rabbitTemplate, RabbitPublisherConfirm publisherConfirm) {
            super(rabbitTemplate, publisherConfirm, topologyRegistry());
        }

        @Override
        protected RabbitRoute route(String destination, Object partitionArg) {
            return new RabbitRoute(
                    PartitionedRabbitMessageSupport.exchange(destination),
                    partitionArg.toString()
            );
        }
    }

    private static PartitionedRabbitProperties topologyRegistry() {
        PartitionedRabbitProperties properties = new PartitionedRabbitProperties();
        properties.getDestinations().put("orders", 2);
        return properties;
    }

    @Getter
    @AllArgsConstructor
    private static class BatchPayload {
        private final String name;

        private final String partitionArg;
    }
}
