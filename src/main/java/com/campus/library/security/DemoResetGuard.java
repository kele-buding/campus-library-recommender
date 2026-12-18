package com.campus.library.security;

import com.campus.library.config.AppProperties;
import com.campus.library.exception.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.springframework.boot.ApplicationArguments;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/** 只在显式启动的本地演示中，让恢复与 API 读写、异步采购刷新互斥。 */
@Component
public class DemoResetGuard implements HandlerInterceptor {
    public static final String PATH = "/api/admin/demo/reset";
    private static final String HELD_LOCK = DemoResetGuard.class.getName() + ".lock";
    private final ReentrantReadWriteLock gate = new ReentrantReadWriteLock(true);
    private final boolean enabled;
    private volatile long generation;

    public DemoResetGuard(ApplicationArguments args, AppProperties properties) {
        enabled = (args.containsOption("seed") || args.containsOption("seed-reset"))
                && properties.isExperimentalClockEnabled() && properties.getCloud().isMockMode();
    }

    public boolean enabled() {
        return enabled;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!enabled) {
            return true;
        }
        boolean reset = "POST".equals(request.getMethod())
                && PATH.equals(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        Lock lock = reset ? gate.writeLock() : gate.readLock();
        if (!lock.tryLock()) {
            throw new ApiException(HttpStatus.CONFLICT, "DEMO_BUSY",
                    "正在处理其他演示操作，请稍后重试。");
        }
        request.setAttribute(HELD_LOCK, lock);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        if (request.getAttribute(HELD_LOCK) instanceof Lock lock) {
            lock.unlock();
        }
    }

    public boolean ownsResetLock() {
        return gate.isWriteLockedByCurrentThread();
    }

    public void resetCommitted() {
        generation++;
    }

    public Runnable decorate(Runnable task) {
        if (!enabled) {
            return task;
        }
        long submitted = generation;
        return () -> {
            gate.readLock().lock();
            try {
                // 恢复前入队的采购任务不得向新数据写回结果。
                if (submitted == generation) {
                    task.run();
                }
            } finally {
                gate.readLock().unlock();
            }
        };
    }
}
