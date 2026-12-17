package com.gachi.gacha.server.member.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface MemberBlockJpaRepository extends JpaRepository<MemberBlock, Long> {

    Optional<MemberBlock> findByBlockerIdAndBlockedId(Long blockerId, Long blockedId);

    boolean existsByBlockerIdAndBlockedId(Long blockerId, Long blockedId);

    List<MemberBlock> findAllByBlockerIdOrderByCreatedAtDesc(Long blockerId);

    @Query("""
            SELECT memberBlock.blockedId
            FROM MemberBlock memberBlock
            WHERE memberBlock.blockerId = :blockerId
            ORDER BY memberBlock.blockedId
            """)
    List<Long> findBlockedMemberIds(Long blockerId);

    @Query("""
            SELECT CASE WHEN COUNT(memberBlock) > 0 THEN true ELSE false END
            FROM MemberBlock memberBlock
            WHERE (memberBlock.blockerId = :firstMemberId AND memberBlock.blockedId = :secondMemberId)
               OR (memberBlock.blockerId = :secondMemberId AND memberBlock.blockedId = :firstMemberId)
            """)
    boolean existsBetween(Long firstMemberId, Long secondMemberId);

    @Query("""
        SELECT CASE WHEN b.blockerId = :authorId THEN b.blockedId ELSE b.blockerId END
        FROM MemberBlock b
        WHERE (b.blockerId = :authorId AND b.blockedId IN :candidateIds)
           OR (b.blockedId = :authorId AND b.blockerId IN :candidateIds)
        """)
    List<Long> findBlockedCandidateIds(
            @Param("authorId") Long authorId,
            @Param("candidateIds") List<Long> candidateIds
    );
}
