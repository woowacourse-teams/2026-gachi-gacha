package com.gachi.gacha.server.common.config;

import com.gachi.gacha.server.chat.presentation.websocket.StompDestinationInterceptor;
import com.gachi.gacha.server.common.auth.websocket.StompAuthInterceptor;
import com.gachi.gacha.server.common.exception.StompErrorHandler;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@Configuration
@EnableWebSocketMessageBroker
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer, DisposableBean, Ordered {

    private static final long HEARTBEAT_INTERVAL_MILLIS = 10_000L;
    private static final int HEARTBEAT_POOL_SIZE = 1;
    private static final String HEARTBEAT_THREAD_NAME_PREFIX = "stomp-heartbeat-";

    private final CorsProperty corsProperty;
    private final StompAuthInterceptor stompAuthInterceptor;
    private final StompDestinationInterceptor stompDestinationInterceptor;
    private final StompErrorHandler stompErrorHandler;
    private final ChatWebSocketChannelProperties chatWebSocketChannelProperties;

    @Nullable
    private ThreadPoolTaskScheduler heartbeatScheduler;

    @Override
    public int getOrder() {
        // Spring Boot의 WebSocket 설정 이후에 전용 실행기를 등록한다.
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void registerStompEndpoints(final StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns(corsProperty.allowedOriginPatternsAsArray());
        registry.setErrorHandler(stompErrorHandler);
    }

    @Override
    public void configureMessageBroker(final MessageBrokerRegistry registry) {
        registry.setApplicationDestinationPrefixes("/app");
        registry.setPreservePublishOrder(true);
        registry.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[]{HEARTBEAT_INTERVAL_MILLIS, HEARTBEAT_INTERVAL_MILLIS})
                .setTaskScheduler(createHeartbeatScheduler());
        registry.setUserDestinationPrefix("/user");
    }

    @Override
    public void configureClientInboundChannel(final ChannelRegistration registration) {
        registration.executor(createChannelExecutor(
                chatWebSocketChannelProperties.inbound(), "stomp-inbound-"
        ));
        registration.interceptors(stompAuthInterceptor, stompDestinationInterceptor);
    }

    @Override
    public void configureClientOutboundChannel(final ChannelRegistration registration) {
        registration.executor(createChannelExecutor(
                chatWebSocketChannelProperties.outbound(), "stomp-outbound-"
        ));
    }

    private ThreadPoolTaskExecutor createChannelExecutor(
            final ChatWebSocketChannelProperties.ExecutorProperties properties,
            final String threadNamePrefix
    ) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.corePoolSize());
        executor.setMaxPoolSize(properties.maxPoolSize());
        executor.setQueueCapacity(properties.queueCapacity());
        executor.setThreadNamePrefix(threadNamePrefix);
        return executor;
    }

    @Override
    public void destroy() {
        if (heartbeatScheduler != null) {
            heartbeatScheduler.shutdown();
        }
    }

    private TaskScheduler createHeartbeatScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(HEARTBEAT_POOL_SIZE);
        scheduler.setThreadNamePrefix(HEARTBEAT_THREAD_NAME_PREFIX);
        scheduler.setDaemon(true);
        scheduler.initialize();
        heartbeatScheduler = scheduler;
        return scheduler;
    }
}
