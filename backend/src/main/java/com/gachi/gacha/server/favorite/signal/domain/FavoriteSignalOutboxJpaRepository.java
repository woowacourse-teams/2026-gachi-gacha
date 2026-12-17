package com.gachi.gacha.server.favorite.signal.domain;

import java.time.LocalDateTime;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface FavoriteSignalOutboxJpaRepository extends JpaRepository<FavoriteSignalOutbox, Long> {

    /**
     * 할 일을 저장한다. 같은 대상의 행이 이미 있으면 상태와 관계없이 PENDING 으로 되돌리고 revision 을 올린다.
     *
     * <p>네이티브 쿼리에는 Auditing이 적용되지 않으므로 시각을 직접 받는다.
     * memberId 가 null 일 때 PostgreSQL이 타입을 알 수 있도록 CAST 를 쓴다.
     */
    @Modifying
    @Query(value = """
            INSERT INTO favorite_signal_outbox
                (member_id, favorite_type, target_id, status, next_attempt_at, created_at, updated_at)
            VALUES (CAST(:memberId AS BIGINT), :favoriteType, :targetId, 'PENDING', :now, :now, :now)
            ON CONFLICT (member_id, favorite_type, target_id) DO UPDATE
            SET status = 'PENDING',
                revision = favorite_signal_outbox.revision + 1,
                attempt_count = 0,
                next_attempt_at = excluded.next_attempt_at,
                last_error = NULL,
                processed_at = NULL,
                updated_at = excluded.updated_at
            """, nativeQuery = true)
    void upsertPending(
            @Param("memberId") @Nullable final Long memberId,
            @Param("favoriteType") final String favoriteType,
            @Param("targetId") final Long targetId,
            @Param("now") final LocalDateTime now
    );

    /**
     * 처리할 할 일을 limit 개까지 가져오고, leaseUntil 까지 다른 워커가 가져가지 못하게 한다.
     * 다른 워커가 고르는 중인 행은 기다리지 않고 건너뛴다.
     *
     * <p>이 시각이 지나도록 끝나지 않은 할 일은 다시 조회 대상이 된다. 워커가 처리하다 죽은 할 일도 이렇게 다시 처리한다.
     */
    @Query(value = """
            UPDATE favorite_signal_outbox
            SET next_attempt_at = :leaseUntil,
                attempt_count = attempt_count + 1,
                updated_at = :now
            WHERE id IN (
                SELECT id
                FROM favorite_signal_outbox
                WHERE status = 'PENDING' AND next_attempt_at <= :now
                ORDER BY next_attempt_at, id
                LIMIT :limit
                FOR UPDATE SKIP LOCKED
            )
            RETURNING *
            """, nativeQuery = true)
    List<FavoriteSignalOutbox> claim(
            @Param("now") final LocalDateTime now,
            @Param("leaseUntil") final LocalDateTime leaseUntil,
            @Param("limit") final int limit
    );

    /** 가져간 뒤 같은 대상이 다시 바뀌었으면(revision 이 다르면) PENDING 으로 남겨 한 번 더 처리하게 한다. */
    @Modifying
    @Query("""
            update FavoriteSignalOutbox o
            set o.status = FavoriteSignalOutboxStatus.DONE, o.lastError = null, o.processedAt = :now, o.updatedAt = :now
            where o.id = :id and o.revision = :revision and o.status = FavoriteSignalOutboxStatus.PENDING
            """)
    int markDone(
            @Param("id") final Long id,
            @Param("revision") final long revision,
            @Param("now") final LocalDateTime now
    );

    /** 실패를 기록한다. 다시 시도할 할 일은 PENDING 으로, 시도를 모두 쓴 할 일은 FAILED 로 남긴다. */
    @Modifying
    @Query("""
            update FavoriteSignalOutbox o
            set o.status = :status, o.nextAttemptAt = :nextAttemptAt, o.lastError = :lastError, o.updatedAt = :now
            where o.id = :id and o.revision = :revision and o.status = FavoriteSignalOutboxStatus.PENDING
            """)
    int markFailure(
            @Param("id") final Long id,
            @Param("revision") final long revision,
            @Param("status") final FavoriteSignalOutboxStatus status,
            @Param("nextAttemptAt") final LocalDateTime nextAttemptAt,
            @Param("lastError") final String lastError,
            @Param("now") final LocalDateTime now
    );

    /**
     * FAILED 할 일을 오래전에 시도한 것부터 limit 개까지 PENDING 으로 되돌리고 되돌린 개수를 반환한다.
     * 서버 여러 대가 동시에 실행해도 같은 행을 두 번 되돌리지 않는다.
     */
    @Modifying
    @Query(value = """
            UPDATE favorite_signal_outbox
            SET status = 'PENDING',
                attempt_count = :attemptCount,
                next_attempt_at = :now,
                updated_at = :now
            WHERE id IN (
                SELECT id
                FROM favorite_signal_outbox
                WHERE status = 'FAILED'
                ORDER BY updated_at, id
                LIMIT :limit
                FOR UPDATE SKIP LOCKED
            )
            """, nativeQuery = true)
    int reopenFailed(
            @Param("attemptCount") final int attemptCount,
            @Param("limit") final int limit,
            @Param("now") final LocalDateTime now
    );
}
