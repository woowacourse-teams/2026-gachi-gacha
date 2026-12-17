package com.gachi.gacha.server.news.domain;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface NewsItemJpaRepository extends JpaRepository<NewsItem, Long> {

    /**
     * 목록에 보이는 소식의 조건. 목록 조회와 새 소식 확인이 같은 기준을 쓰도록 한 곳에 둔다.
     *
     * <p>공개 시각이 지났고, 끝난 지 오래된 소식은 뺀다. 숨기는 기준은 종료일이다.
     * 종료일이 없으면 시작일, 둘 다 없으면 공개 시각을 기준으로 같은 기간이 지나면 숨긴다.
     * {@code :hideBefore} 보다 일찍 끝난 소식은 숨기고, {@code :hideBeforeAt} 은 그 날의 시작 시각으로 날짜가 없는 소식의 공개 시각과 비교한다.
     */
    String VISIBLE = """
             item.topic = :topic and item.publishedAt <= :now
              and ((candidate.endDate is not null and candidate.endDate >= :hideBefore)
                or (candidate.endDate is null and candidate.startDate is not null and candidate.startDate >= :hideBefore)
                or (candidate.endDate is null and candidate.startDate is null and item.publishedAt >= :hideBeforeAt))
            """;

    /**
     * 목록에 보여줄 소식. 한 주제의 소식은 주 2회 수집해서 많아야 수십 건이라 정렬과 페이징은 호출하는 쪽에서 한다.
     */
    @Query("select item from NewsItem item join fetch item.candidate candidate where" + VISIBLE)
    List<NewsItem> findVisible(
            @Param("topic") String topic,
            @Param("now") LocalDateTime now,
            @Param("hideBefore") LocalDate hideBefore,
            @Param("hideBeforeAt") LocalDateTime hideBeforeAt
    );

    /**
     * 목록에 보이는 소식의 ID. 새 소식이 있는지만 볼 때 {@code Limit.of(1)} 로 하나만 읽는다.
     */
    @Query("select item.id from NewsItem item join item.candidate candidate where" + VISIBLE)
    List<Long> findVisibleIds(
            @Param("topic") String topic,
            @Param("now") LocalDateTime now,
            @Param("hideBefore") LocalDate hideBefore,
            @Param("hideBeforeAt") LocalDateTime hideBeforeAt,
            Limit limit
    );

    /**
     * 목록에 보이는 소식 중 {@code after} 보다 늦게 공개된 소식의 ID. 마지막으로 탭을 본 뒤의 새 소식을 찾는다.
     */
    @Query("select item.id from NewsItem item join item.candidate candidate where" + VISIBLE + " and item.publishedAt > :after")
    List<Long> findVisibleIdsPublishedAfter(
            @Param("topic") String topic,
            @Param("now") LocalDateTime now,
            @Param("hideBefore") LocalDate hideBefore,
            @Param("hideBeforeAt") LocalDateTime hideBeforeAt,
            @Param("after") LocalDateTime after,
            Limit limit
    );

    /**
     * 목록에 보이는 소식이 하나라도 있는지. 하나만 읽고 멈춘다.
     */
    default boolean existsVisible(final String topic, final LocalDateTime now, final LocalDate hideBefore) {
        return !findVisibleIds(topic, now, hideBefore, hideBefore.atStartOfDay(), Limit.of(1)).isEmpty();
    }

    /**
     * 목록에 보이는 소식 중 {@code after} 보다 늦게 공개된 소식이 있는지. 하나만 읽고 멈춘다.
     */
    default boolean existsVisiblePublishedAfter(
            final String topic,
            final LocalDateTime now,
            final LocalDate hideBefore,
            final LocalDateTime after
    ) {
        return !findVisibleIdsPublishedAfter(topic, now, hideBefore, hideBefore.atStartOfDay(), after, Limit.of(1)).isEmpty();
    }

    /**
     * 이미 공개된 링크. 같은 링크의 소식이 다시 수집돼도 승인 요청에 올리지 않으려고 찾는다.
     */
    @Query("select item.linkKey from NewsItem item where item.topic = :topic and item.linkKey in :linkKeys")
    List<String> findPublishedLinkKeys(@Param("topic") String topic, @Param("linkKeys") Collection<String> linkKeys);

    /**
     * 한 회차에서 공개한 소식. 발송할 푸시 문구를 만들 때 쓴다.
     */
    @Query("select item from NewsItem item join fetch item.candidate candidate where candidate.batchId = :batchId")
    List<NewsItem> findAllByBatchId(@Param("batchId") Long batchId);

    /**
     * 한 회차에서 공개한 소식의 공개 시각을 한 번에 바꾼다. 발송이 미뤄지면 목록 공개 시각도 같이 미룬다.
     * 벌크 수정이라 Auditing 이 동작하지 않아서 수정 시각도 함께 넣는다.
     */
    @Modifying
    @Query("""
            update NewsItem item set item.publishedAt = :publishedAt, item.updatedAt = :now
            where item.candidate.id in (select candidate.id from NewsCandidate candidate where candidate.batchId = :batchId)
            """)
    int reschedule(@Param("batchId") Long batchId, @Param("publishedAt") LocalDateTime publishedAt, @Param("now") LocalDateTime now);
}
