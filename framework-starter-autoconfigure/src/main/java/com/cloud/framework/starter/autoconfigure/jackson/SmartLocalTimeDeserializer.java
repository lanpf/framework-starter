package com.cloud.framework.starter.autoconfigure.jackson;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalTimeDeserializer;

import java.io.IOException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

public final class SmartLocalTimeDeserializer extends LocalTimeDeserializer {

    static final SmartLocalTimeDeserializer INSTANCE = new SmartLocalTimeDeserializer();

    private final DateTimeFormatter configured;

    public SmartLocalTimeDeserializer() {
        this.configured = null;
    }

    SmartLocalTimeDeserializer(String pattern) {
        this.configured = DateTimeFormatter.ofPattern(pattern);
    }

    @Override
    public LocalTime deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (parser.hasToken(JsonToken.VALUE_STRING)) {
            String text = parser.getText().trim();

            LocalTime configuredValue = SmartDateTimePattern.parseConfigured(text, configured, LocalTime::from);
            if (configuredValue != null) {
                return configuredValue;
            }
            SmartDateTimePattern matchedPattern = SmartDateTimePattern.match(text);
            if (matchedPattern != null) {
                return matchedPattern.parseLocalTime(text);
            }
        }

        return super.deserialize(parser, context);
    }
}
