package com.gachi.gacha.server.favorite.signal.application;

import com.gachi.gacha.server.favorite.signal.domain.FavoriteSignalOutbox;
import com.gachi.gacha.server.favorite.signal.infra.FavoriteSignalExecutorConfig;
import java.util.List;
import java.util.concurrent.Semaphore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * 저장된 할 일을 꺼내 관심 신호를 갱신한다.
 *
 * <p>스케줄러는 빈 스레드 수만큼만 할 일을 가져와 넘긴다. 더 가져오면 차례를 기다리는 동안 가져간 시간이 지나
 * 다른 워커가 같은 할 일을 또 가져간다. 일을 마친 스레드는 남은 할 일이 없을 때까지 하나씩 이어서 처리한다.
 *
 * <p>같은 할 일이 두 번 실행돼도 결과는 같다. {@link FavoriteSignalService} 가 현재 찜 상태로 신호를 다시 만든다.
 */
@Slf4j
@Component
public class FavoriteSignalOutboxWorker {

    private final FavoriteSignalOutboxService outboxService;
    private final FavoriteSignalService favoriteSignalService;
    private final ThreadPoolTaskExecutor executor;
    private final int failedRetryLimit;
    private final Semaphore idleThreads = new Semaphore(FavoriteSignalExecutorConfig.POOL_SIZE);

    public FavoriteSignalOutboxWorker(
            final FavoriteSignalOutboxService outboxService,
            final FavoriteSignalService favoriteSignalService,
            @Qualifier(FavoriteSignalExecutorConfig.EXECUTOR_NAME) final ThreadPoolTaskExecutor executor,
            @Value("${favorite.signal.outbox.failed-retry.limit}") final int failedRetryLimit
    ) {
        this.outboxService = outboxService;
        this.favoriteSignalService = favoriteSignalService;
        this.executor = executor;
        this.failedRetryLimit = failedRetryLimit;
    }

    @Scheduled(
            fixedDelayString = "${favorite.signal.outbox.poll-delay}",
            initialDelayString = "${favorite.signal.outbox.poll-delay}")
    public void poll() {
        int idle = idleThreads.drainPermits();
        if (idle == 0) {
            return;
        }
        int started = 0;
        try {
            started = submit(outboxService.claim(idle));
        } catch (Exception e) {
            // 가져왔지만 넘기지 못한 할 일은 가져간 시간이 지나면 다시 조회된다.
            log.error("관심 신호 할 일을 가져오지 못했습니다.", e);
        } finally {
            idleThreads.release(idle - started);
        }
    }

    /** 할 일을 실행기에 넘기고 넘긴 개수를 반환한다. 실행기가 거절하면 남은 할 일은 가져간 시간이 지난 뒤 다시 조회된다. */
    private int submit(final List<FavoriteSignalOutbox> tasks) {
        for (int i = 0; i < tasks.size(); i++) {
            if (!trySubmit(tasks.get(i))) {
                log.warn("관심 신호 실행기가 작업을 받지 않아 {}건을 다음 조회로 미룹니다.", tasks.size() - i);
                return i;
            }
        }
        return tasks.size();
    }

    private boolean trySubmit(final FavoriteSignalOutbox task) {
        try {
            executor.execute(() -> runUntilEmpty(task));
            return true;
        } catch (TaskRejectedException e) {
            return false;
        }
    }

    /**
     * 시도를 모두 쓴 할 일도 주기적으로 다시 시도해 찜과 신호를 맞춘다.
     * 새로 들어온 할 일이 밀리지 않도록 한 번에 되돌리는 개수를 제한한다. 처리는 다음 poll() 이 맡는다.
     */
    @Scheduled(
            fixedDelayString = "${favorite.signal.outbox.failed-retry.fixed-delay}",
            initialDelayString = "${favorite.signal.outbox.failed-retry.initial-delay}")
    public void retryFailed() {
        try {
            int reopened = outboxService.retryFailed(failedRetryLimit);
            if (reopened > 0) {
                log.info("실패한 관심 신호 할 일 {}건을 다시 시도합니다.", reopened);
            }
        } catch (Exception e) {
            log.error("실패한 관심 신호 할 일을 되돌리지 못했습니다.", e);
        }
    }

    private void runUntilEmpty(final FavoriteSignalOutbox first) {
        try {
            List<FavoriteSignalOutbox> tasks = List.of(first);
            while (!tasks.isEmpty()) {
                process(tasks.getFirst());
                // 서버가 종료 중이면 새 할 일을 가져오지 않는다. 남은 할 일은 다시 뜬 서버가 처리한다.
                tasks = isShuttingDown() ? List.of() : outboxService.claim(1);
            }
        } catch (Exception e) {
            log.error("관심 신호 할 일 처리를 멈춥니다. 다음 조회 때 이어서 처리합니다.", e);
        } finally {
            idleThreads.release();
        }
    }

    private void process(final FavoriteSignalOutbox task) {
        try {
            rebuild(task);
            outboxService.complete(task);
        } catch (Exception e) {
            if (outboxService.fail(task, e)) {
                log.error("관심 신호 갱신을 포기합니다. outboxId={} type={} targetId={} attempts={}",
                        task.getId(), task.getFavoriteType(), task.getTargetId(), task.getAttemptCount(), e);
                return;
            }
            log.warn("관심 신호 갱신에 실패해 다시 시도합니다. outboxId={} type={} targetId={} attempts={}",
                    task.getId(), task.getFavoriteType(), task.getTargetId(), task.getAttemptCount(), e);
        }
    }

    private void rebuild(final FavoriteSignalOutbox task) {
        Long memberId = task.getMemberId();
        Long targetId = task.getTargetId();
        if (memberId == null) {
            favoriteSignalService.rebuildForTrade(targetId);
            return;
        }
        switch (task.getFavoriteType()) {
            case TRADE -> favoriteSignalService.rebuildForTradeFavorite(memberId, targetId);
            case GACHA -> favoriteSignalService.rebuildForGachaFavorite(memberId, targetId);
            case STORE -> favoriteSignalService.rebuildForStoreFavorite(memberId, targetId);
        }
    }

    private boolean isShuttingDown() {
        return executor.getThreadPoolExecutor().isShutdown();
    }
}
