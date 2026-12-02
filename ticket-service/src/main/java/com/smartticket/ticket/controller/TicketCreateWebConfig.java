package com.smartticket.ticket.controller;

import com.smartticket.ticket.service.TicketCreationService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 註冊建單 API 的權限檢查。 */
@Configuration(proxyBeanMethods = false)
@RequiredArgsConstructor
public class TicketCreateWebConfig implements WebMvcConfigurer {

    private final TicketCreationService creationService;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new TicketCreateAccessInterceptor(creationService));
    }
}
