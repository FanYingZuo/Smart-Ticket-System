package com.smartticket.dashboard.web;

import jakarta.servlet.DispatcherType;
import org.apache.catalina.Container;
import org.apache.catalina.Context;
import org.apache.catalina.Lifecycle;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/** 註冊錯誤紀錄需要的元件（architecture.md 4.2）。 */
@Configuration(proxyBeanMethods = false)
public class ErrorLogConfig {

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> errorLogValveCustomizer(LoggingSystem loggingSystem) {
        return factory -> {
            factory.addEngineValves(new ErrorLogValve());
            factory.addContextCustomizers(context -> context.addLifecycleListener(event -> {
                if (Lifecycle.BEFORE_START_EVENT.equals(event.getType())) {
                    silenceServletExceptionLog(loggingSystem, context);
                }
            }));
        };
    }

    @Bean
    ExceptionCaptureResolver exceptionCaptureResolver() {
        return new ExceptionCaptureResolver();
    }

    /** 排在最外層，其他 filter 丟出的例外也能涵蓋；error dispatch 不套用。 */
    @Bean
    FilterRegistrationBean<CommittedResponseFilter> committedResponseFilter() {
        FilterRegistrationBean<CommittedResponseFilter> registration =
                new FilterRegistrationBean<>(new CommittedResponseFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ASYNC);
        return registration;
    }

    /**
     * 關閉 Tomcat 對 DispatcherServlet 路徑上未捕捉例外的 "Servlet.service() ... threw exception" log：
     * 它會印出例外訊息原文（可能含輸入值），同一個錯誤由 {@link ErrorLogValve} 以清理後的堆疊記錄。
     * logger 名稱含巢狀方括號，無法寫在 logging.level 設定中；同一個 JVM 內第二個之後的 Tomcat
     * engine 名稱會加上序號，因此依啟動時的實際名稱組出。只關閉這一個 logger，
     * 啟動階段的容器錯誤（context 層 logger）不受影響。
     */
    private static void silenceServletExceptionLog(LoggingSystem loggingSystem, Context context) {
        Container host = context.getParent();
        String path = context.getName().isEmpty() ? "/" : context.getName();
        loggingSystem.setLogLevel("org.apache.catalina.core.ContainerBase.[" + host.getParent().getName()
                + "].[" + host.getName() + "].[" + path + "].[dispatcherServlet]", LogLevel.OFF);
    }
}
