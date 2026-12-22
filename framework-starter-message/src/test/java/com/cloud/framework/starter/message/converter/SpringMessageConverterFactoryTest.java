package com.cloud.framework.starter.message.converter;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.messaging.converter.ByteArrayMessageConverter;
import org.springframework.messaging.converter.CompositeMessageConverter;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.converter.MessageConverter;
import org.springframework.messaging.converter.StringMessageConverter;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

class SpringMessageConverterFactoryTest {

    @Test
    void shouldCreateDefaultSpringMessageConverters() {
        CompositeMessageConverter converter = assertInstanceOf(
                CompositeMessageConverter.class,
                SpringMessageConverterFactory.create()
        );
        List<MessageConverter> converters = converter.getConverters();

        assertInstanceOf(ByteArrayMessageConverter.class, converters.get(0));
        assertInstanceOf(StringMessageConverter.class, converters.get(1));
        assertInstanceOf(MappingJackson2MessageConverter.class, converters.get(2));
    }

    @Test
    void shouldReuseTheApplicationObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("mapper", mapper);
        CompositeMessageConverter converter = assertInstanceOf(CompositeMessageConverter.class,
                new MessageConverterAutoConfiguration().defaultMessageConverter(beans.getBeanProvider(ObjectMapper.class)));
        MappingJackson2MessageConverter jackson = assertInstanceOf(
                MappingJackson2MessageConverter.class, converter.getConverters().get(2));
        assertSame(mapper, jackson.getObjectMapper());
    }
}
