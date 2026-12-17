package com.gachi.gacha.server.favorite.signal.infra;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 관심 신호 갱신 전용 스레드 풀. 갱신 작업은 Advisory Lock 을 기다리는 동안에도 DB 커넥션을 하나씩 잡고 있다.
 * 기본 비동기 풀(8개)에서 실행하면 같은 글에 작업이 몰릴 때 커넥션 풀(10개)을 대부분 차지하므로 동시 실행 수를 제한한다.
 *
 * <p>스레드는 2개로 시작한다. 알림 풀(4개)과 합쳐 커넥션을 최대 6개까지 쓰므로 API 와 채팅에 4개가 남는다.
 * 1개로 두면 오래 걸리는 갱신 하나가 나머지를 모두 막는다.
 *
 * <p>FavoriteSignalOutboxWorker 가 빈 스레드 수만큼만 작업을 넘기므로 큐에는 거의 쌓이지 않는다.
 * 종료할 때까지 끝나지 않은 작업은 outbox 에 남아 있어 다시 뜬 서버가 처리한다.
 */
@Configuration
public class FavoriteSignalExecutorConfig {

    public static final String EXECUTOR_NAME = "favoriteSignalExecutor";
    public static final int POOL_SIZE = 2;

    private static final int AWAIT_TERMINATION_SECONDS = 10;

    @Bean(name = EXECUTOR_NAME)
    public ThreadPoolTaskExecutor favoriteSignalExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(POOL_SIZE);
        executor.setMaxPoolSize(POOL_SIZE);
        executor.setThreadNamePrefix("favorite-signal-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(AWAIT_TERMINATION_SECONDS);
        return executor;
    }
}
