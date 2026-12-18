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
 * 그래서 큐는 스레드 수만큼만 둔다. 작업을 마친 스레드가 풀로 돌아가기 직전에 다음 작업이 들어오는 경우를 받아 준다.
 * 종료할 때까지 끝나지 않은 작업은 outbox 에 남아 있어 다시 뜬 서버가 처리한다.
 *
 * <p>거절 정책은 기본 AbortPolicy 를 그대로 쓴다. 워커는 넘기지 못한 작업의 스레드 자리를 예외로 알아채 되돌린다.
 * 예외 없이 작업을 버리는 정책(DiscardPolicy, 로그만 남기는 핸들러)을 쓰면 그 자리가 영영 돌아오지 않아 워커가 멈춘다.
 * 넘기지 못한 할 일은 가져간 시간(1분)이 지나면 다시 조회되므로 사라지지 않는다.
 */
@Configuration
public class FavoriteSignalExecutorConfig {

    public static final String EXECUTOR_NAME = "favoriteSignalExecutor";
    public static final int POOL_SIZE = 2;

    private static final int QUEUE_CAPACITY = POOL_SIZE;

    private static final int AWAIT_TERMINATION_SECONDS = 10;

    @Bean(name = EXECUTOR_NAME)
    public ThreadPoolTaskExecutor favoriteSignalExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(POOL_SIZE);
        executor.setMaxPoolSize(POOL_SIZE);
        executor.setQueueCapacity(QUEUE_CAPACITY);
        executor.setThreadNamePrefix("favorite-signal-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(AWAIT_TERMINATION_SECONDS);
        return executor;
    }
}
