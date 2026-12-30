package com.cloud.framework.starter.autoconfigure.jackson;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateDeserializer;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

public final class SmartLocalDateDeserializer extends LocalDateDeserializer {

    static final SmartLocalDateDeserializer INSTANCE = new SmartLocalDateDeserializer();

    private final DateTimeFormatter configured;

    public SmartLocalDateDeserializer() {
        this.configured = null;
    }

    SmartLocalDateDeserializer(String pattern) {
        this.configured = DateTimeFormatter.ofPattern(pattern);
    }

    private SmartLocalDateDeserializer(SmartLocalDateDeserializer source, JsonFormat.Shape shape) {
        super(source, shape);
        this.configured = source.configured;
    }

    @Override
    protected LocalDateDeserializer withShape(JsonFormat.Shape shape) {
        return new SmartLocalDateDeserializer(this, shape);
    }

    @Override
    public LocalDate deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (parser.hasToken(JsonToken.VALUE_STRING)) {
            String text = parser.getText().trim();

            LocalDate configuredValue = SmartDateTimePattern.parseConfigured(text, configured, LocalDate::from);
            if (configuredValue != null) {
                return configuredValue;
            }
            SmartDateTimePattern matchedPattern = SmartDateTimePattern.match(text);
            if (matchedPattern != null) {
                return matchedPattern.parseLocalDate(text);
            }
        }

        return super.deserialize(parser, context);
    }
}
