package com.gachi.gacha.server.favorite.signal.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.gachi.gacha.server.favorite.signal.domain.FavoriteSignalOutbox;
import com.gachi.gacha.server.favorite.signal.domain.FavoriteType;
import com.gachi.gacha.server.favorite.signal.infra.FavoriteSignalExecutorConfig;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** 워커가 할 일을 나눠 받고 이어서 처리하는 흐름. DB 동작은 FavoriteSignalOutboxRecoveryTest 에서 확인한다. */
class FavoriteSignalOutboxWorkerTest {

    private static final Long MEMBER_ID = 1L;
    private static final long TIMEOUT_MILLIS = 3000;
    private static final int FAILED_RETRY_LIMIT = 7;

    private final FavoriteSignalOutboxService outboxService = mock(FavoriteSignalOutboxService.class);
    private final FavoriteSignalService signals = mock(FavoriteSignalService.class);
    private ThreadPoolTaskExecutor executor;
    private FavoriteSignalOutboxWorker worker;

    @BeforeEach
    void setUp() {
        executor = new FavoriteSignalExecutorConfig().favoriteSignalExecutor();
        executor.initialize();
        worker = new FavoriteSignalOutboxWorker(outboxService, signals, executor, FAILED_RETRY_LIMIT);
    }

    @AfterEach
    void tearDown() {
        executor.shutdown();
    }

    @Test
    @DisplayName("할 일의 종류에 맞는 신호 갱신을 실행하고, 남은 할 일이 없을 때까지 이어서 처리한다")
    void poll_processesUntilEmpty() {
        FavoriteSignalOutbox trade = task(MEMBER_ID, FavoriteType.TRADE, 10L);
        FavoriteSignalOutbox gacha = task(MEMBER_ID, FavoriteType.GACHA, 20L);
        FavoriteSignalOutbox store = task(MEMBER_ID, FavoriteType.STORE, 30L);
        FavoriteSignalOutbox allMembers = task(null, FavoriteType.TRADE, 40L);
        given(outboxService.claim(FavoriteSignalExecutorConfig.POOL_SIZE)).willReturn(List.of(trade));
        given(outboxService.claim(1))
                .willReturn(List.of(gacha), List.of(store), List.of(allMembers), List.of());

        worker.poll();

        verify(outboxService, timeout(TIMEOUT_MILLIS)).complete(allMembers);
        verify(outboxService).complete(trade);
        verify(outboxService).complete(gacha);
        verify(outboxService).complete(store);
        verify(signals).rebuildForTradeFavorite(MEMBER_ID, 10L);
        verify(signals).rebuildForGachaFavorite(MEMBER_ID, 20L);
        verify(signals).rebuildForStoreFavorite(MEMBER_ID, 30L);
        verify(signals).rebuildForTrade(40L);
    }

    @Test
    @DisplayName("신호 갱신이 실패하면 실패를 기록하고 다음 할 일을 이어서 처리한다")
    void failedTask_doesNotStopNextTask() {
        FavoriteSignalOutbox broken = task(MEMBER_ID, FavoriteType.TRADE, 10L);
        FavoriteSignalOutbox next = task(MEMBER_ID, FavoriteType.TRADE, 20L);
        RuntimeException error = new IllegalStateException("갱신 실패");
        willThrow(error).given(signals).rebuildForTradeFavorite(MEMBER_ID, 10L);
        given(outboxService.claim(FavoriteSignalExecutorConfig.POOL_SIZE)).willReturn(List.of(broken));
        given(outboxService.claim(1)).willReturn(List.of(next), List.of());

        worker.poll();

        verify(outboxService, timeout(TIMEOUT_MILLIS)).complete(next);
        verify(outboxService).fail(broken, error);
        verify(outboxService, never()).complete(broken);
    }

    @Test
    @DisplayName("모든 스레드가 일하는 중이면 할 일을 더 가져오지 않고, 끝나면 다시 가져온다")
    void busyThreads_claimNothing() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        FavoriteSignalOutbox first = task(MEMBER_ID, FavoriteType.TRADE, 10L);
        FavoriteSignalOutbox second = task(MEMBER_ID, FavoriteType.TRADE, 20L);
        willAnswer(invocation -> release.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
                .given(signals).rebuildForTradeFavorite(eq(MEMBER_ID), any());
        given(outboxService.claim(FavoriteSignalExecutorConfig.POOL_SIZE))
                .willReturn(List.of(first, second), List.of());
        given(outboxService.claim(1)).willReturn(List.of());

        worker.poll();
        worker.poll();
        verify(outboxService, times(1)).claim(anyInt());

        release.countDown();
        verify(outboxService, timeout(TIMEOUT_MILLIS).times(2)).claim(1);
        awaitIdle();
        worker.poll();
        verify(outboxService, times(2)).claim(FavoriteSignalExecutorConfig.POOL_SIZE);
    }

    @Test
    @DisplayName("할 일 조회가 실패해도 다음 조회 때 다시 가져온다")
    void claimFailure_releasesThreads() {
        given(outboxService.claim(FavoriteSignalExecutorConfig.POOL_SIZE))
                .willThrow(new IllegalStateException("DB 연결 실패"))
                .willReturn(List.of());

        worker.poll();
        worker.poll();

        verify(outboxService, times(2)).claim(FavoriteSignalExecutorConfig.POOL_SIZE);
    }

    @Test
    @DisplayName("실행기가 작업을 거절하면 넘기지 못한 만큼 스레드 자리를 되돌려 다음 조회 때 다시 가져온다")
    void rejectedTask_releasesThreads() {
        ThreadPoolTaskExecutor rejecting = mock(ThreadPoolTaskExecutor.class);
        willAnswer(invocation -> null)
                .willThrow(new TaskRejectedException("대기열 가득 참"))
                .given(rejecting).execute(any(Runnable.class));
        FavoriteSignalOutboxWorker rejectingWorker =
                new FavoriteSignalOutboxWorker(outboxService, signals, rejecting, FAILED_RETRY_LIMIT);
        FavoriteSignalOutbox accepted = task(MEMBER_ID, FavoriteType.TRADE, 10L);
        FavoriteSignalOutbox rejected = task(MEMBER_ID, FavoriteType.TRADE, 20L);
        given(outboxService.claim(FavoriteSignalExecutorConfig.POOL_SIZE)).willReturn(List.of(accepted, rejected));
        given(outboxService.claim(1)).willReturn(List.of());

        rejectingWorker.poll();
        rejectingWorker.poll();

        // 받아 준 작업은 아직 실행 중이므로 거절된 한 자리만 돌아온다.
        verify(outboxService).claim(1);
    }

    @Test
    @DisplayName("실패한 할 일은 설정한 개수까지만 되돌린다")
    void retryFailed_usesConfiguredLimit() {
        worker.retryFailed();

        verify(outboxService).retryFailed(FAILED_RETRY_LIMIT);
    }

    @Test
    @DisplayName("서버가 종료 중이면 하던 일만 끝내고 새 할 일을 가져오지 않는다")
    void shutdown_stopsClaiming() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FavoriteSignalOutbox running = task(MEMBER_ID, FavoriteType.TRADE, 10L);
        willAnswer(invocation -> {
            started.countDown();
            return release.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        }).given(signals).rebuildForTradeFavorite(MEMBER_ID, 10L);
        given(outboxService.claim(FavoriteSignalExecutorConfig.POOL_SIZE)).willReturn(List.of(running));

        worker.poll();
        assertThat(started.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)).isTrue();
        executor.initiateShutdown();
        release.countDown();

        assertThat(executor.getThreadPoolExecutor().awaitTermination(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)).isTrue();
        verify(outboxService).complete(running);
        verify(outboxService, never()).claim(1);
    }

    private void awaitIdle() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MILLIS);
        while (executor.getActiveCount() > 0) {
            assertThat(System.nanoTime()).isLessThan(deadline);
            Thread.sleep(10);
        }
    }

    private FavoriteSignalOutbox task(final Long memberId, final FavoriteType type, final Long targetId) {
        FavoriteSignalOutbox task = mock(FavoriteSignalOutbox.class);
        given(task.getMemberId()).willReturn(memberId);
        given(task.getFavoriteType()).willReturn(type);
        given(task.getTargetId()).willReturn(targetId);
        return task;
    }
}
