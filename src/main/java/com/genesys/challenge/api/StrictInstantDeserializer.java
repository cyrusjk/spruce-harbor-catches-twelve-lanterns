package com.genesys.challenge.api;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.exc.InvalidFormatException;

import java.time.Instant;
import java.time.format.DateTimeParseException;

/**
 * An instant arrives as ISO-8601 text or not at all. Jackson's own deserializer also reads a bare number
 * as an epoch, so 1700000000 would be stored as 1970-01-20 when the caller meant a timestamp. A rejected
 * value is reported as {@link InvalidFormatException}, which {@link RequestErrorHandler} turns into the
 * same "is not an instant" message a malformed string gets.
 */
class StrictInstantDeserializer extends ValueDeserializer<Instant> {

    @Override
    public Instant deserialize(JsonParser parser, DeserializationContext context) {
        String text = parser.getValueAsString();
        if (JsonToken.VALUE_STRING != parser.currentToken()) {
            throw InvalidFormatException.from(parser, "an instant must be ISO-8601 text",
                    text, Instant.class);
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException e) {
            throw InvalidFormatException.from(parser, e.getMessage(), text, Instant.class);
        }
    }
}
