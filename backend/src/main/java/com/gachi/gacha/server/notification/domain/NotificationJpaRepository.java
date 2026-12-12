package com.gachi.gacha.server.notification.domain;

import com.gachi.gacha.server.common.exception.ErrorCode;
import com.gachi.gacha.server.notification.domain.exception.NotificationNotFoundException;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface NotificationJpaRepository extends JpaRepository<Notification, Long> {

    interface ReceiverNotificationCount {
        Long getReceiverId();
        Long getNotificationCount();
    }

    @Query("""
        SELECT n.receiverId AS receiverId, COUNT(n) AS notificationCount
        FROM Notification n
        WHERE n.receiverId IN :receiverIds
          AND n.type = :type
          AND n.createdAt >= :startOfToday
        GROUP BY n.receiverId
        """)
    List<ReceiverNotificationCount> countDailyByReceiverIds(
            @Param("receiverIds") Collection<Long> receiverIds,
            @Param("type") NotificationType type,
            @Param("startOfToday") LocalDateTime startOfToday
    );

    /**
     * 추천 알림을 한 번에 저장하고 새로 저장된 알림만 반환한다. 이미 있는 알림은 건너뛴다.
     *
     * <p>같은 글을 동시에 처리하는 작업끼리 교착 상태에 빠지지 않도록 회원 ID 순서로 저장한다.
     * 네이티브 쿼리에는 Auditing이 적용되지 않으므로 생성 시각을 직접 받는다.
     */
    @Query(value = """
            INSERT INTO notification
                (receiver_id, type, trade_id, actor_name, preview, is_read, created_at, updated_at)
            SELECT m.id, 'TRADE_RECOMMENDATION', :tradeId, :actorName, :preview, FALSE, :now, :now
            FROM member m
            WHERE m.id IN (:receiverIds)
            ORDER BY m.id
            ON CONFLICT (trade_id, receiver_id) WHERE type = 'TRADE_RECOMMENDATION' DO NOTHING
            RETURNING *
            """, nativeQuery = true)
    List<Notification> insertNewTradeRecommendations(
            @Param("receiverIds") Collection<Long> receiverIds,
            @Param("tradeId") Long tradeId,
            @Param("actorName") String actorName,
            @Param("preview") String preview,
            @Param("now") LocalDateTime now
    );

    List<Notification> findByReceiverIdOrderByIdDesc(final Long receiverId, final Pageable pageable);

    List<Notification> findByReceiverIdAndIdLessThanOrderByIdDesc(
            final Long receiverId,
            final Long lastNotificationId,
            final Pageable pageable
    );

    long countByReceiverIdAndIsReadFalse(final Long receiverId);

    Optional<Notification> findByIdAndReceiverId(final Long id, final Long receiverId);

    boolean existsByReceiverIdAndTradeIdAndType(final Long receiverId, final Long tradeId, final NotificationType type);

    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE Notification notification
            SET notification.isRead = true
            WHERE notification.receiverId = :receiverId
              AND notification.isRead = false
            """)
    void readAllByReceiverId(final Long receiverId);

    long countByReceiverIdAndTypeAndCreatedAtGreaterThanEqual(final Long receiverId, final NotificationType type, final LocalDateTime createdAt);

    /**
     * 남의 알림과 없는 알림을 구분하지 않는다. 다른 회원의 알림 ID가 존재하는지 드러내지 않기 위해서다.
     */
    default Notification getByIdAndReceiverId(final Long id, final Long receiverId) {
        return findByIdAndReceiverId(id, receiverId)
                .orElseThrow(() -> new NotificationNotFoundException(ErrorCode.NOTIFICATION_NOT_FOUND));
    }
}
