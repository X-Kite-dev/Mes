package com.kitex.mom.plan.config;

import io.lettuce.core.SocketOptions;
import org.springframework.boot.autoconfigure.data.redis.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * 为 PLAN 的 Redis 长连接启用 TCP 保活，帮助客户端发现空闲期间失效的连接并自动重连。
 */
@Configuration(proxyBeanMethods = false)
public class PlanRedisConfiguration {

    /**
     * 沿用 Spring Boot 已配置的集群、超时和安全选项，只调整空闲连接探测。
     */
    @Bean
    LettuceClientConfigurationBuilderCustomizer planRedisKeepAlive() {
        SocketOptions.KeepAliveOptions keepAlive = SocketOptions.KeepAliveOptions.builder()
                .enable()
                .idle(Duration.ofSeconds(30))
                .interval(Duration.ofSeconds(10))
                .count(3)
                .build();

        return builder -> builder.build().getClientOptions().ifPresent(options -> {
            SocketOptions socket = options.getSocketOptions().mutate().keepAlive(keepAlive).build();
            builder.clientOptions(options.mutate().socketOptions(socket).build());
        });
    }
}
