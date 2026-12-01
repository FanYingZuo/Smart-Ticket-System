package com.smartticket.ticket.controller;

import com.smartticket.ticket.service.WorkClosureService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 註冊臨時停班 API 的權限檢查。 */
@Configuration(proxyBeanMethods = false)
@RequiredArgsConstructor
public class WorkClosureWebConfig implements WebMvcConfigurer {

    private final WorkClosureService workClosureService;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new WorkClosureAccessInterceptor(workClosureService));
    }
}
