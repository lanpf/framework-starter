package com.cloud.framework.starter.message.rabbitmq.partitioned.listener;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.message.rabbitmq.internal.RabbitHandlerMethodFactory;
import com.cloud.framework.starter.message.rabbitmq.internal.RabbitInitialization;
import com.cloud.framework.starter.message.rabbitmq.partitioned.PartitionedRabbitTopologyRegistry;
import com.cloud.framework.starter.message.rabbitmq.partitioned.support.PartitionedRabbitMessageSupport;
import com.cloud.framework.starter.message.rabbitmq.topology.RabbitTopologyInitializer;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.listener.MethodRabbitListenerEndpoint;
import org.springframework.amqp.rabbit.listener.MessageListenerContainer;
import org.springframework.amqp.rabbit.listener.RabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.convert.ConversionService;
import org.springframework.messaging.converter.MessageConverter;
import org.springframework.messaging.handler.annotation.support.MessageHandlerMethodFactory;
import org.springframework.util.StringUtils;
import org.springframework.validation.Validator;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;

@Slf4j
@RequiredArgsConstructor
public class PartitionedRabbitListenerAnnotationBeanPostProcessor
        implements BeanPostProcessor, Ordered, BeanFactoryAware, SmartInitializingSingleton {

    public static final String PARTITIONED_CONTAINER_FACTORY_BEAN_NAME = "partitionedRabbitListenerContainerFactory";

    private final ObjectProvider<RabbitListenerEndpointRegistry> endpointRegistry;

    private final ObjectProvider<MessageConverter> messageConverter;

    private final ObjectProvider<ConversionService> conversionService;

    private final ObjectProvider<Validator> validator;

    private final ObjectProvider<PartitionedRabbitTopologyRegistry> topologyRegistry;

    private final ObjectProvider<RabbitTopologyInitializer> topologyInitializer;


    private final ConcurrentMap<Class<?>, Map<Method, PartitionedRabbitListener>> annotatedMethodsCache = new ConcurrentHashMap<>();
    // 同一把锁决定目的地归属及由启动快照还是当前线程注册。锁内不解析 Bean 或调用注册表。
    private final Map<String, ListenerMetadata> metadataCache = new HashMap<>();
    private final RabbitInitialization startup = new RabbitInitialization();
    private List<ListenerMetadata> startupListeners;

    private final AtomicReference<MessageHandlerMethodFactory> messageHandlerMethodFactory = new AtomicReference<>();

    @Setter
    private BeanFactory beanFactory;

    @Override
    public int getOrder() {
        return LOWEST_PRECEDENCE;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        Class<?> targetClass = AopUtils.getTargetClass(bean);
        Map<Method, PartitionedRabbitListener> annotatedMethods = this.annotatedMethodsCache.computeIfAbsent(targetClass, this::buildListenerMethods);
        if (annotatedMethods.isEmpty()) {
            return bean;
        }
        List<ListenerMetadata> listeners = new ArrayList<>();
        annotatedMethods.forEach((method, annotation) -> listeners.add(metadata(annotation, method, bean, beanName)));
        List<ListenerMetadata> immediate = new ArrayList<>();
        List<ListenerMetadata> duplicates = new ArrayList<>();
        synchronized (metadataCache) {
            for (ListenerMetadata listener : listeners) {
                if (metadataCache.putIfAbsent(listener.getDestination(), listener) != null) {
                    duplicates.add(listener);
                } else if (startupListeners != null) {
                    immediate.add(listener);
                }
            }
        }
        for (ListenerMetadata duplicate : duplicates) {
            log.warn("Ignored @PartitionedRabbitListener {}#{}: duplicate destination {}",
                    beanName, duplicate.getMethod().getName(), duplicate.getDestination());
        }
        if (!immediate.isEmpty()) {
            registerLateListeners(immediate);
        }
        log.debug("Processed {} @PartitionedRabbitListener methods on bean '{}'", annotatedMethods.size(), beanName);
        return bean;
    }

    @Override
    public void afterSingletonsInstantiated() {
        startup.run(() -> {
            topologyInitializer.ifAvailable(RabbitTopologyInitializer::initialize);
            synchronized (metadataCache) {
                if (startupListeners == null) {
                    startupListeners = List.copyOf(metadataCache.values());
                }
            }
            for (ListenerMetadata listener : startupListeners) {
                registerListenerContainers(listener, null);
            }
            annotatedMethodsCache.clear();
        });
    }

    private Map<Method, PartitionedRabbitListener> buildListenerMethods(Class<?> targetClass) {
        return MethodIntrospector.selectMethods(
                targetClass,
                (MethodIntrospector.MetadataLookup<PartitionedRabbitListener>) method ->
                        AnnotatedElementUtils.findMergedAnnotation(method, PartitionedRabbitListener.class)
        );
    }

    private ListenerMetadata metadata(
            PartitionedRabbitListener annotation,
            Method method,
            Object bean,
            String beanName
    ) {
        validate(annotation, method);
        return new ListenerMetadata(
                annotation.destination(),
                resolveContainerFactoryName(annotation.containerFactory()),
                beanName,
                bean,
                AopUtils.selectInvocableMethod(method, bean.getClass())
        );
    }

    // 延迟 Bean 创建失败时 Spring 可能丢弃实例，不能让已启动的分区继续引用它。
    private void registerLateListeners(List<ListenerMetadata> listeners) {
        List<Registration> created = new ArrayList<>();
        try {
            for (ListenerMetadata listener : listeners) {
                registerListenerContainers(listener, created);
            }
        } catch (RuntimeException | Error failure) {
            for (int i = created.size() - 1; i >= 0; i--) {
                created.get(i).release(failure);
            }
            synchronized (metadataCache) {
                for (ListenerMetadata listener : listeners) {
                    metadataCache.remove(listener.getDestination(), listener);
                }
            }
            throw failure;
        }
    }

    private void registerListenerContainers(ListenerMetadata metadata, List<Registration> created) {
        int partitions = topologyRegistry.getObject().partitions(metadata.getDestination());
        while (metadata.nextPartition < partitions) {
            Registration registration = registerListenerContainer(metadata, metadata.nextPartition);
            if (created != null) {
                created.add(registration);
            }
            metadata.nextPartition++;
        }
    }

    private Registration registerListenerContainer(ListenerMetadata metadata, int index) {
        MethodRabbitListenerEndpoint endpoint = new MethodRabbitListenerEndpoint();
        endpoint.setMethod(metadata.getMethod());
        endpoint.setBean(metadata.getBean());
        endpoint.setMessageHandlerMethodFactory(messageHandlerMethodFactory());
        endpoint.setId(getEndpointId(metadata, index));
        endpoint.setBeanFactory(this.beanFactory);
        endpoint.setQueueNames(PartitionedRabbitMessageSupport.queue(metadata.getDestination(), index));

        RabbitListenerEndpointRegistry registry = endpointRegistry.getObject();
        RabbitListenerContainerFactory<?> factory = resolveContainerFactory(metadata.getContainerFactoryBeanName());
        Registration registration = new Registration(registry, endpoint.getId());
        try {
            registry.registerListenerContainer(endpoint, target -> {
                registration.container = factory.createListenerContainer(target);
                return registration.container;
            }, true);
            return registration;
        } catch (RuntimeException | Error failure) {
            registration.release(failure);
            throw failure;
        }
    }

    // Spring 可能先登记容器再启动。仅清理本次工厂创建的实例，保留原始注册异常。
    @RequiredArgsConstructor
    private static final class Registration {
        private final RabbitListenerEndpointRegistry registry;
        private final String id;
        private MessageListenerContainer container;

        void release(Throwable failure) {
            if (container == null) {
                return;
            }
            try {
                if (registry.getListenerContainer(id) == container) {
                    registry.unregisterListenerContainer(id);
                }
            } catch (RuntimeException cleanup) {
                suppress(failure, cleanup);
            }
            try {
                container.stop();
            } catch (RuntimeException cleanup) {
                suppress(failure, cleanup);
            }
            if (container instanceof DisposableBean disposable) {
                try {
                    disposable.destroy();
                } catch (Exception cleanup) {
                    suppress(failure, cleanup);
                }
            }
        }

        private static void suppress(Throwable failure, Exception cleanup) {
            if (failure != cleanup) {
                failure.addSuppressed(cleanup);
            }
        }
    }

    private void validate(PartitionedRabbitListener annotation, Method method) {
        if (!StringUtils.hasText(annotation.destination())) {
            throw FrameworkException.configurationInvalid(
                    "@PartitionedRabbitListener destination must not be blank on " + method
            );
        }
    }

    private String resolveContainerFactoryName(String containerFactoryBeanName) {
        if (StringUtils.hasText(containerFactoryBeanName)) {
            return containerFactoryBeanName;
        }
        return PARTITIONED_CONTAINER_FACTORY_BEAN_NAME;
    }


    private RabbitListenerContainerFactory<?> resolveContainerFactory(String containerFactoryBeanName) {
        if (this.beanFactory.containsBean(containerFactoryBeanName)) {
            return this.beanFactory.getBean(containerFactoryBeanName, RabbitListenerContainerFactory.class);
        }

        throw FrameworkException.dependencyMissing(
                "No partitioned RabbitListenerContainerFactory available for " + containerFactoryBeanName
        );
    }

    private MessageHandlerMethodFactory messageHandlerMethodFactory() {
        MessageHandlerMethodFactory factory = this.messageHandlerMethodFactory.get();
        if (factory != null) {
            return factory;
        }
        RabbitHandlerMethodFactory candidate = new RabbitHandlerMethodFactory(
                beanFactory, messageConverter, conversionService);
        this.validator.ifUnique(candidate::setValidator);
        candidate.afterPropertiesSet();
        MessageHandlerMethodFactory existing = this.messageHandlerMethodFactory.compareAndExchange(null, candidate);
        return existing == null ? candidate : existing;
    }

    private String getEndpointId(ListenerMetadata metadata, Integer index) {
        return metadata.getBeanName() + "#" + metadata.getMethod().getName() + ":" + metadata.getDestination() + "." + index;
    }

    @Getter
    @RequiredArgsConstructor
    private static class ListenerMetadata {
        private final String destination;

        private final String containerFactoryBeanName;

        private final String beanName;

        private final Object bean;

        private final Method method;

        // 单个注册者维护进度，启动失败重试从首个未完成分区继续。
        private int nextPartition;
    }
}
