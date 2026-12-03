package com.smartticket.kb.controller;

import com.smartticket.kb.service.ArticleService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 註冊文章 API 的權限檢查。 */
@Configuration(proxyBeanMethods = false)
@RequiredArgsConstructor
public class ArticleWebConfig implements WebMvcConfigurer {

    private final ArticleService articleService;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new ArticleAccessInterceptor(articleService));
    }
}
