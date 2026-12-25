package com.monindo.protocol.modbus.client;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * The timer that all clients of the process share. A task must not block: it only starts a thread. The thread ends when
 * there was no task for a while, so it keeps no class loader alive.
 */
final class SharedTimer {

    static final String THREAD_NAME = "modbus-client-timer";
    /** How long the thread stays without a task. */
    private static final int IDLE_SECONDS = 10;

    static final ScheduledExecutorService INSTANCE = create();

    private SharedTimer() {
    }

    private static ScheduledExecutorService create() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = Thread.ofPlatform().daemon().name(THREAD_NAME).inheritInheritableThreadLocals(false)
                    .unstarted(task);
            // Not the class loader of the application that happens to be first.
            thread.setContextClassLoader(ClassLoader.getSystemClassLoader());
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        executor.setKeepAliveTime(IDLE_SECONDS, TimeUnit.SECONDS);
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }
}
