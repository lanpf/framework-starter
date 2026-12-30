package com.cloud.framework.starter.message.rabbitmq.internal;

import org.springframework.amqp.rabbit.listener.adapter.AmqpMessageHandlerMethodFactory;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.convert.ConversionService;
import org.springframework.messaging.converter.GenericMessageConverter;
import org.springframework.messaging.converter.MessageConverter;

/** 普通与分区监听器共用的参数转换配置。调用方设置校验器等扩展后再初始化。 */
public final class RabbitHandlerMethodFactory extends AmqpMessageHandlerMethodFactory {

    public RabbitHandlerMethodFactory(BeanFactory beans, ObjectProvider<MessageConverter> converters,
                                      ObjectProvider<ConversionService> services) {
        setBeanFactory(beans);
        ConversionService service = services.getIfUnique();
        if (service != null) {
            setConversionService(service);
        }
        // AMQP 的载荷解析器使用子类自己的转换器字段，必须显式调用 setter。
        setMessageConverter(converters.getIfAvailable(() -> service == null
                ? new GenericMessageConverter() : new GenericMessageConverter(service)));
    }
}
