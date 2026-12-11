package com.gachi.gacha.server.trade.domain;

import com.gachi.gacha.server.common.exception.ErrorCode;
import com.gachi.gacha.server.trade.domain.exception.TradeNotFoundException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.NonNull;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * {@link JpaSpecificationExecutor}를 함께 상속하는 이유는 목록 조회 때문이다. keyword / categoryIds / status가
 * 모두 선택값이라 {@code @Query}로 쓰면 같은 WHERE 절이 네 벌로 복사되므로, 필터 조립은
 * {@link TradeSpecifications}에 맡기고 여기서는 {@code findAll(Specification, Pageable)}을 쓴다.
 * 자세한 근거는 {@link TradeSpecifications} 주석 참고.
 */
@Repository
public interface TradeJpaRepository extends JpaRepository<Trade, Long>, JpaSpecificationExecutor<Trade> {

    default Trade getById(@NonNull final Long tradeId) {
        return findById(tradeId).orElseThrow(() -> new TradeNotFoundException(ErrorCode.TRADE_NOT_FOUND));
    }

    default Trade getByIdWithCategories(@NonNull final Long tradeId) {
        return findByIdWithCategories(tradeId).orElseThrow(() -> new TradeNotFoundException(ErrorCode.TRADE_NOT_FOUND));
    }

    Page<Trade> findAllByMemberId(final Long memberId, final Pageable pageable);

    Page<Trade> findAllByMemberIdAndStatus(final Long memberId, final TradeStatus status, final Pageable pageable);

    @Query("SELECT t FROM Trade t " +
            "LEFT JOIN FETCH t.tradeCategories tc " +
            "LEFT JOIN FETCH tc.category c " +
            "WHERE t.id = :id")
    Optional<Trade> findByIdWithCategories(@Param("id") final Long id);

    /**
     * 목록 조회에서 카테고리 N+1을 막기 위해, 이미 페이징이 끝난 ID들만 카테고리와 함께 다시 가져온다.
     * <p>
     * 이 쿼리에 직접 {@code Pageable}을 넘기면 안 된다. 컬렉션을 fetch join 한 상태로 페이징하면 Hibernate가
     * 조건에 맞는 행을 전부 메모리에 올린 뒤 잘라내기 때문이다(HHH000104). 그래서 페이징은 앞단에서 끝내고
     * 이 쿼리는 "정해진 ID 목록을 채워 넣는" 역할만 한다.
     */
    @Query("SELECT DISTINCT t FROM Trade t " +
            "LEFT JOIN FETCH t.tradeCategories tc " +
            "LEFT JOIN FETCH tc.category c " +
            "WHERE t.id IN :ids")
    List<Trade> findByIdsWithCategories(@Param("ids") final List<Long> ids);

    @Query("select t.id from Trade t where t.id > :lastId order by t.id")
    List<Long> findIdsAfter(@Param("lastId") final Long lastId, final Pageable pageable);

    @Modifying(flushAutomatically = true)
    @Query(value = """
            UPDATE trade
            SET search_revision = search_revision + 1, updated_at = GREATEST(updated_at, :updatedAt)
            WHERE id = :id AND is_deleted = false
            """, nativeQuery = true)
    void incrementSearchRevision(@Param("id") final Long id, @Param("updatedAt") final LocalDateTime updatedAt);

    @Query(value = """
            SELECT id FROM trade WHERE id > :lastId ORDER BY id LIMIT :limit
            """, nativeQuery = true)
    List<Long> findIdsAfterIncludingDeleted(@Param("lastId") final long lastId, @Param("limit") final int limit);

    @Query(value = """
            SELECT id, search_revision AS "searchRevision"
            FROM trade WHERE is_deleted = true AND id IN (:ids)
            """, nativeQuery = true)
    List<DeletedSearchRevision> findDeletedSearchRevisions(@Param("ids") final List<Long> ids);

    interface DeletedSearchRevision {
        long getId();

        long getSearchRevision();
    }

    // 증분 동기화에서 삭제된 글도 찾을 수 있도록 엔티티의 @SQLRestriction을 우회한다.
    @Query(value = """
            SELECT id
            FROM trade
            WHERE (is_deleted = false AND updated_at >= :since)
                OR (is_deleted = true AND deleted_at >= :since)
            ORDER BY id
            """, nativeQuery = true)
    List<Long> findIdsModifiedAfter(@Param("since") final LocalDateTime since);
}
