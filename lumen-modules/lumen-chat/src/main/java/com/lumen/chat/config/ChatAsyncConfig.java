package com.lumen.chat.config;

import lombok.extern.slf4j.Slf4j;
import com.lumen.common.tenant.helper.TenantHelper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 聊天异步执行线程池。
 *
 * <p>为什么必须单独建池：之前智能体对话与多知识库检索都用
 * {@code CompletableFuture.runAsync} / {@code supplyAsync}，跑在 JVM 共享的
 * ForkJoinPool.commonPool 上——</p>
 * <ul>
 *   <li>commonPool 的并行度默认等于 CPU 核数-1，几条大模型/检索任务就会把整个 JVM
 *       所有依赖 commonPool 的地方（并行流等）一起拖住；</li>
 *   <li>它是阻塞型任务（等模型返回、等向量库），本来就不适合放进计算型池；</li>
 *   <li>池里没有租户上下文，多租户场景下 SQL 会因为拿不到 tenant_id 而查错库或查空。</li>
 * </ul>
 *
 * <p>这里给一个有界队列 + 明确拒绝策略的池：队列满时直接拒绝，
 * 由调用方向用户回"当前排队较多"，而不是无限堆任务把内存吃穿。</p>
 *
 */
@Slf4j
@Configuration
public class ChatAsyncConfig {

    /** 核心线程数 */
    private static final int CORE_POOL_SIZE = 8;
    /** 最大线程数 */
    private static final int MAX_POOL_SIZE = 32;
    /** 队列容量：按"一次对话一个任务"的量级，200 已能吸收突发 */
    private static final int QUEUE_CAPACITY = 200;

    @Bean(name = "chatAsyncExecutor")
    public ThreadPoolTaskExecutor chatAsyncExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(CORE_POOL_SIZE);
        executor.setMaxPoolSize(MAX_POOL_SIZE);
        executor.setQueueCapacity(QUEUE_CAPACITY);
        executor.setKeepAliveSeconds(60);
        executor.setThreadNamePrefix("chat-async-");
        // 队列满即拒绝：让上游给用户明确反馈，避免任务无限堆积
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setTaskDecorator(new TenantContextTaskDecorator());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }

    /**
     * 把提交线程的租户上下文带进执行线程。
     *
     * <p>不加这层，异步任务里的 SQL 会落到"无租户"分支：单租户环境看起来正常，
     * 多租户环境就是查不到数据或串到默认租户。</p>
     */
    static class TenantContextTaskDecorator implements TaskDecorator {
        @Override
        public Runnable decorate(Runnable runnable) {
            String tenantId = TenantHelper.getTenantId();
            return () -> {
                if (tenantId == null) {
                    runnable.run();
                    return;
                }
                TenantHelper.dynamic(tenantId, runnable);
            };
        }
    }
}
