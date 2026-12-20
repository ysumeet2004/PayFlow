package com.payflow.shared.web;

import java.math.BigDecimal;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.StdSerializer;

@Configuration(proxyBeanMethods = false)
public class JsonConfig {

    static final class DecimalAsString extends StdSerializer<BigDecimal> {

        DecimalAsString() {
            super(BigDecimal.class);
        }

        @Override
        public void serialize(BigDecimal value, JsonGenerator gen, SerializationContext context) {
            gen.writeString(value.toPlainString());
        }
    }

    @Bean
    public JsonMapperBuilderCustomizer decimalsAsStrings() {
        return builder -> builder.addModule(new SimpleModule("payflow-money").addSerializer(BigDecimal.class, new DecimalAsString()));
    }
}
