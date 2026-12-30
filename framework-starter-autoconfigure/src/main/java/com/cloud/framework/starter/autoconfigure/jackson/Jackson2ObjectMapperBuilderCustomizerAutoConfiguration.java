package com.cloud.framework.starter.autoconfigure.jackson;

import com.fasterxml.jackson.databind.util.StdDateFormat;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.boot.autoconfigure.jackson.JacksonProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.util.ClassUtils;

import java.util.TimeZone;

@RequiredArgsConstructor
@AutoConfiguration
@ConditionalOnClass(Jackson2ObjectMapperBuilder.class)
@EnableConfigurationProperties(JacksonProperties.class)
public class Jackson2ObjectMapperBuilderCustomizerAutoConfiguration {
    private final JacksonProperties jacksonProperties;

    @Bean
    @Order(1)
    public Jackson2ObjectMapperBuilderCustomizer smartDateFormatCustomizer() {
        return this::configureDateFormat;
    }

    private void configureDateFormat(Jackson2ObjectMapperBuilder builder) {
        String pattern = jacksonProperties.getDateFormat();
        // Boot owns its default format and explicitly configured DateFormat classes.
        if (pattern == null || ClassUtils.isPresent(pattern, null)) {
            return;
        }
        SmartDateFormat format = new SmartDateFormat(new StdDateFormat(), pattern);
        TimeZone zone = jacksonProperties.getTimeZone();
        format.setTimeZone(zone != null ? zone : StdDateFormat.getDefaultTimeZone());
        builder.dateFormat(format);
    }
}
