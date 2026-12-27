package ru.vkr.rca.app.config;

import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
class ApplicationConfig {

    /** С точностью PostgreSQL: окна инцидента в памяти и в базе совпадают. */
    @Bean
    Clock clock() {
        return Clock.tick(Clock.systemUTC(), Duration.of(1, ChronoUnit.MICROS));
    }

    /** Автоматические расследования: ограниченный пул, при остановке идущие дорабатывают в пределах срока. */
    @Bean
    ThreadPoolTaskExecutor investigationExecutor(RcaProperties props) {
        RcaProperties.Background settings = props.background();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("investigation-");
        executor.setCorePoolSize(settings.parallelism());
        executor.setMaxPoolSize(settings.parallelism());
        executor.setQueueCapacity(settings.queueCapacity());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationMillis(settings.shutdownTimeout().toMillis());
        return executor;
    }

    /** Контракт и Swagger UI: /openapi.yaml и /swagger-ui.html. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty("vkr.rca.swagger-ui")
    static class SwaggerUiConfig implements WebMvcConfigurer {

        @Override
        public void addResourceHandlers(ResourceHandlerRegistry registry) {
            registry.addResourceHandler("/openapi.yaml", "/swagger-ui.html").addResourceLocations("classpath:/openapi/");
        }
    }
}
