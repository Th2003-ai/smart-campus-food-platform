package com.campus.delivery.config;

import com.campus.delivery.common.security.XssStringDeserializer;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 给 Spring MVC 的请求 JSON 字符串统一加 XSS 清洗。 */
@Configuration
public class JacksonXssConfig {

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer xssStringCustomizer() {
        return builder -> builder.deserializerByType(String.class, new XssStringDeserializer());
    }
}
