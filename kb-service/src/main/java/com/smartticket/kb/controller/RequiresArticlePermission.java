package com.smartticket.kb.controller;

import com.smartticket.kb.service.ArticleAction;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 標示端點需要的文章權限，由 {@link ArticleAccessInterceptor} 讀取。 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@interface RequiresArticlePermission {

    ArticleAction value();
}
