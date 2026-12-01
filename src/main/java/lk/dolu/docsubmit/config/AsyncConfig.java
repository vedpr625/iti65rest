package lk.dolu.docsubmit.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Enables the @Async handoff-to-repository calls and the @Scheduled recovery
 * sweep. A small dedicated pool keeps handoff work off the HTTP request
 * threads without competing with them for Tomcat's own pool.
 */
@Configuration
@EnableAsync
@EnableScheduling
public class AsyncConfig {

    @Bean(name = "handoffExecutor")
    public TaskExecutor handoffExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(8);
        executor.setQueueCapacity(100);
        executor.setThreadNamePrefix("repo-handoff-");
        executor.initialize();
        return executor;
    }
}
