package com.gachi.gacha.server.favorite.signal.domain;

import com.gachi.gacha.server.common.domain.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * 관심 신호 갱신 할 일. 대상마다 한 행만 두므로 저장은 항상
 * {@link FavoriteSignalOutboxJpaRepository#upsertPending} 으로 한다.
 */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "favorite_signal_outbox")
public class FavoriteSignalOutbox extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** null 이면 그 교환글을 찜한 모든 회원의 신호를 갱신한다. */
    @Nullable
    @Column(name = "member_id")
    private Long memberId;

    @Enumerated(EnumType.STRING)
    @Column(name = "favorite_type", nullable = false, length = 20)
    private FavoriteType favoriteType;

    @Column(name = "target_id", nullable = false)
    private Long targetId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private FavoriteSignalOutboxStatus status;

    /** 같은 대상이 바뀔 때마다 1씩 오른다. 처리 중에 들어온 변경을 알아채는 데 쓴다. */
    @Column(nullable = false)
    private long revision;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "next_attempt_at", nullable = false)
    private LocalDateTime nextAttemptAt;

    @Nullable
    @Column(name = "last_error", columnDefinition = "text")
    private String lastError;

    @Nullable
    @Column(name = "processed_at")
    private LocalDateTime processedAt;
}
