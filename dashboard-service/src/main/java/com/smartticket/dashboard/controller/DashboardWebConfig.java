package com.smartticket.dashboard.controller;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 註冊統計 API 的權限檢查。 */
@Configuration(proxyBeanMethods = false)
public class DashboardWebConfig implements WebMvcConfigurer {

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new DashboardAccessInterceptor());
    }
}
