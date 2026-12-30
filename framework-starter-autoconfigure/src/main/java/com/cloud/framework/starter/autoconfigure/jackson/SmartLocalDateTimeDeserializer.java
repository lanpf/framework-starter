package com.cloud.framework.starter.autoconfigure.jackson;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonTokenId;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateTimeDeserializer;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

public final class SmartLocalDateTimeDeserializer extends LocalDateTimeDeserializer {

    static final SmartLocalDateTimeDeserializer INSTANCE = new SmartLocalDateTimeDeserializer();

    private final DateTimeFormatter configured;

    public SmartLocalDateTimeDeserializer() {
        this.configured = null;
    }

    SmartLocalDateTimeDeserializer(String pattern) {
        this.configured = DateTimeFormatter.ofPattern(pattern);
    }

    @Override
    public LocalDateTime deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (parser.hasTokenId(JsonTokenId.ID_STRING)) {
            String text = parser.getText().trim();

            LocalDateTime configuredValue = SmartDateTimePattern.parseConfigured(text, configured, LocalDateTime::from);
            if (configuredValue != null) {
                return configuredValue;
            }
            SmartDateTimePattern matchedPattern = SmartDateTimePattern.match(text);
            if (matchedPattern != null) {
                return matchedPattern.parseLocalDateTime(text);
            }
        }

        return super.deserialize(parser, context);
    }
}
