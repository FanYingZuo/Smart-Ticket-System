package com.smartticket.dashboard.web;

import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 將 {@link RequestIdValve} 掛到內嵌 Tomcat 的 engine pipeline。 */
@Configuration(proxyBeanMethods = false)
public class RequestIdConfig {

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> requestIdValveCustomizer() {
        return factory -> factory.addEngineValves(new RequestIdValve());
    }
}
