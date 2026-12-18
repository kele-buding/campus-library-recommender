package com.campus.library.config;

import com.campus.library.security.AuthInterceptor;
import com.campus.library.security.DemoResetGuard;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 注册 DU-01 角色白名单与资源归属拦截器。
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;
    private final DemoResetGuard demoReset;

    public WebMvcConfig(AuthInterceptor authInterceptor, DemoResetGuard demoReset) {
        this.demoReset = demoReset;
        this.authInterceptor = authInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(demoReset).addPathPatterns("/api/**");
        registry.addInterceptor(authInterceptor).addPathPatterns("/api/**");
    }
}
