package com.gachi.gacha.server.favorite.signal.application;

import com.gachi.gacha.server.favorite.signal.domain.FavoriteSignalOutbox;
import com.gachi.gacha.server.favorite.signal.domain.FavoriteSignalOutboxJpaRepository;
import com.gachi.gacha.server.favorite.signal.domain.FavoriteSignalOutboxStatus;
import com.gachi.gacha.server.favorite.signal.domain.FavoriteType;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 관심 신호 갱신 할 일을 저장하고 상태를 바꾼다.
 *
 * <p>저장(enqueue)은 찜이나 추론 결과와 함께 커밋되고 함께 롤백돼야 하므로 진행 중인 트랜잭션이 없으면 예외를 던진다.
 * 워커가 쓰는 나머지 메서드는 각각 짧은 트랜잭션 하나다. 신호를 갱신하는 동안에는 할 일 행을 잠그지 않는다.
 */
@Service
@RequiredArgsConstructor
public class FavoriteSignalOutboxService {

    public static final int MAX_ATTEMPTS = 5;

    /** 가져간 할 일을 이 시간 안에 끝내지 못하면 다른 워커가 다시 가져간다. */
    private static final Duration LEASE = Duration.ofMinutes(1);
    private static final Duration FIRST_RETRY_DELAY = Duration.ofSeconds(30);
    private static final int RETRY_DELAY_MULTIPLIER = 4;
    private static final int MAX_ERROR_LENGTH = 1000;

    private final FavoriteSignalOutboxJpaRepository outboxJpaRepository;

    /** 회원 한 명의 찜이 바뀌었을 때 그 찜의 신호 갱신을 저장한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(final Long memberId, final FavoriteType favoriteType, final Long targetId) {
        outboxJpaRepository.upsertPending(memberId, favoriteType.name(), targetId, LocalDateTime.now());
    }

    /** 교환글의 추론 결과가 바뀌었을 때 그 글을 찜한 모든 회원의 신호 갱신을 한 행으로 저장한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueForAllTradeFavorites(final Long tradeId) {
        outboxJpaRepository.upsertPending(null, FavoriteType.TRADE.name(), tradeId, LocalDateTime.now());
    }

    @Transactional
    public List<FavoriteSignalOutbox> claim(final int limit) {
        LocalDateTime now = LocalDateTime.now();
        return outboxJpaRepository.claim(now, now.plus(LEASE), limit);
    }

    @Transactional
    public void complete(final FavoriteSignalOutbox task) {
        outboxJpaRepository.markDone(task.getId(), task.getRevision(), LocalDateTime.now());
    }

    /** 실패를 기록하고, 더 시도하지 않을 할 일이면 true 를 반환한다. */
    @Transactional
    public boolean fail(final FavoriteSignalOutbox task, final Exception cause) {
        boolean exhausted = task.getAttemptCount() >= MAX_ATTEMPTS;
        LocalDateTime now = LocalDateTime.now();
        outboxJpaRepository.markFailure(
                task.getId(),
                task.getRevision(),
                exhausted ? FavoriteSignalOutboxStatus.FAILED : FavoriteSignalOutboxStatus.PENDING,
                now.plus(retryDelay(task.getAttemptCount())),
                describe(cause),
                now
        );
        return exhausted;
    }

    /** 포기했던 할 일을 limit 개까지 한 번씩만 더 시도하게 한다. 또 실패하면 바로 FAILED 로 돌아간다. */
    @Transactional
    public int retryFailed(final int limit) {
        return outboxJpaRepository.reopenFailed(MAX_ATTEMPTS - 1, limit, LocalDateTime.now());
    }

    /** 30초, 2분, 8분, 32분. 잠깐의 장애에 시도를 다 쓰지 않도록 간격을 늘린다. */
    private Duration retryDelay(final int attemptCount) {
        return FIRST_RETRY_DELAY.multipliedBy((long) Math.pow(RETRY_DELAY_MULTIPLIER, attemptCount - 1));
    }

    private String describe(final Exception cause) {
        // PostgreSQL 의 text 에는 NUL 문자를 저장할 수 없다.
        String error = cause.toString().replace("\0", "");
        return error.substring(0, Math.min(error.length(), MAX_ERROR_LENGTH));
    }
}
