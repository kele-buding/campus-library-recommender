package com.campus.library.config;

import com.campus.library.security.DemoResetGuard;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration(proxyBeanMethods = false)
public class PurchaseRefreshConfiguration {

    @Bean(defaultCandidate = false)
    public ThreadPoolTaskExecutor purchaseRefreshExecutor(DemoResetGuard demoReset) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setTaskDecorator(demoReset::decorate);
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(64);
        executor.setThreadNamePrefix("purchase-refresh-");
        executor.setAwaitTerminationSeconds(5);
        return executor;
    }
}
