package com.genesys.challenge;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.type.LogicalType;

/**
 * A value must arrive as the JSON type its field declares. "8" for a sensor id and "1.5" for a value would
 * otherwise be stored as a reading the caller did not send.
 * <p>
 * Narrow on purpose — a per-type refusal, not {@code ALLOW_COERCION_OF_SCALARS}, which would also discard
 * the offending value and leave every message saying "the wrong type" instead of naming it. The other
 * coercion of that kind, a bare number as recorded_at, is refused by
 * {@link com.genesys.challenge.api.StrictInstantDeserializer}: the standard instant deserializer reads an
 * epoch before any coercion rule is consulted.
 */
@Configuration(proxyBeanMethods = false)
class StrictJsonConfiguration {

    @Bean
    JsonMapperBuilderCustomizer refuseValuesOfTheWrongJsonType() {
        // Integer covers int, Float covers BigDecimal: both refuse a quoted number
        return builder -> builder
                .withCoercionConfig(LogicalType.Integer,
                        config -> config.setCoercion(CoercionInputShape.String, CoercionAction.Fail))
                .withCoercionConfig(LogicalType.Float,
                        config -> config.setCoercion(CoercionInputShape.String, CoercionAction.Fail));
    }
}
