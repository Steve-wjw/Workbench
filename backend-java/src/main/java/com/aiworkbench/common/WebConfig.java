package com.aiworkbench.common;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * Web 层基础配置。
 *
 * <p>CORS 由 SecurityConfiguration 管理；此处仅提供 HTTP 客户端构造器。
 */
@Configuration
public class WebConfig {

    /**
     * 创建统一的 RestClient 构造器。
     *
     * @return RestClient 构造器
     */
    @Bean
    RestClient.Builder restClientBuilder() {
        return RestClient.builder();
    }
}
