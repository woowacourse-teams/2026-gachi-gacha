package com.gachi.gacha.server.news.domain;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface NewsMemberTopicJpaRepository extends JpaRepository<NewsMemberTopic, Long> {

    Optional<NewsMemberTopic> findByMemberIdAndTopic(Long memberId, String topic);

    /**
     * 행이 없을 때만 만든다. 같은 회원의 첫 요청이 동시에 들어와도 한쪽이 실패하지 않도록 DB 가 중복을 걸러낸다.
     */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            INSERT INTO news_member_topic (member_id, topic, subscribed, created_at, updated_at)
            VALUES (:memberId, :topic, false, :now, :now)
            ON CONFLICT (member_id, topic) DO NOTHING
            """, nativeQuery = true)
    void insertIfAbsent(@Param("memberId") Long memberId, @Param("topic") String topic, @Param("now") LocalDateTime now);

    /**
     * 탭을 본 시각만 바꾼다. 엔티티를 불러와 저장하면 함께 읽어 둔 구독 여부까지 다시 써서,
     * 그 사이에 바뀐 구독 선택을 되돌릴 수 있다. 벌크 수정이라 Auditing 이 동작하지 않아서 수정 시각도 함께 넣는다.
     */
    @Modifying
    @Query("""
            update NewsMemberTopic topic set topic.lastViewedAt = :now, topic.updatedAt = :now
            where topic.memberId = :memberId and topic.topic = :topic
            """)
    int updateLastViewedAt(@Param("memberId") Long memberId, @Param("topic") String topic, @Param("now") LocalDateTime now);

    /**
     * 그 주제를 구독 중인 회원. 푸시를 받을 사람이다.
     */
    @Query("select topic.memberId from NewsMemberTopic topic where topic.topic = :topic and topic.subscribed = true")
    List<Long> findSubscribedMemberIds(@Param("topic") String topic);
}
