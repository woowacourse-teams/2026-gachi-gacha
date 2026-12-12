package com.gachi.gacha.server.chat.presentation.websocket;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.Executor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.messaging.support.AbstractSubscribableChannel;
import org.springframework.messaging.support.ExecutorSubscribableChannel;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "CHAT_WS_INBOUND_CORE_POOL_SIZE=7",
        "CHAT_WS_INBOUND_MAX_POOL_SIZE=13",
        "CHAT_WS_INBOUND_QUEUE_CAPACITY=23",
        "CHAT_WS_OUTBOUND_CORE_POOL_SIZE=11",
        "CHAT_WS_OUTBOUND_MAX_POOL_SIZE=17",
        "CHAT_WS_OUTBOUND_QUEUE_CAPACITY=29"
})
class StompChannelExecutorTest {

    @Autowired
    @Qualifier("clientInboundChannel")
    private AbstractSubscribableChannel inboundChannel;

    @Autowired
    @Qualifier("clientOutboundChannel")
    private AbstractSubscribableChannel outboundChannel;

    @Test
    void 채널마다_전용_스레드풀_설정이_적용된다() {
        Executor inboundExecutor = ((ExecutorSubscribableChannel) inboundChannel).getExecutor();
        Executor outboundExecutor = ((ExecutorSubscribableChannel) outboundChannel).getExecutor();

        assertThat(inboundExecutor).isNotSameAs(outboundExecutor);
        assertExecutor(inboundExecutor, 7, 13, 23);
        assertExecutor(outboundExecutor, 11, 17, 29);
    }

    private void assertExecutor(
            final Executor channelExecutor,
            final int corePoolSize,
            final int maxPoolSize,
            final int queueCapacity
    ) {
        assertThat(channelExecutor).isInstanceOfSatisfying(ThreadPoolTaskExecutor.class, executor -> {
            var pool = executor.getThreadPoolExecutor();
            assertThat(pool.getCorePoolSize()).isEqualTo(corePoolSize);
            assertThat(pool.getMaximumPoolSize()).isEqualTo(maxPoolSize);
            assertThat(executor.getQueueCapacity()).isEqualTo(queueCapacity);
        });
    }
}
