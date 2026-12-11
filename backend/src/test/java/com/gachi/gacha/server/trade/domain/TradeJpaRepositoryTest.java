package com.gachi.gacha.server.trade.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.gachi.gacha.server.chat.domain.ChatRoom;
import com.gachi.gacha.server.chat.domain.ChatRoomJpaRepository;
import com.gachi.gacha.server.member.domain.Member;
import com.gachi.gacha.server.member.domain.MemberJpaRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class TradeJpaRepositoryTest {

    @Autowired
    private TradeJpaRepository tradeJpaRepository;

    @Autowired
    private MemberJpaRepository memberJpaRepository;

    @Autowired
    private ChatRoomJpaRepository chatRoomJpaRepository;

    @Autowired
    private EntityManager entityManager;

    @Test
    @DisplayName("신규 거래의 버전은 1이며 수정과 소프트 삭제가 버전을 차례대로 올린다")
    void advancesTheSearchRevisionOnUpdateAndDelete() {
        Member owner = memberJpaRepository.save(Member.builder().nickname("revision-owner").build());
        Trade trade = tradeJpaRepository.save(Trade.builder().member(owner).title("가챠 교환").build());
        long id = trade.getId();
        entityManager.flush();
        entityManager.clear();
        Trade current = tradeJpaRepository.findById(id).orElseThrow();
        assertThat(current.getSearchRevision()).isEqualTo(1L);

        LocalDateTime updatedAt = current.getUpdatedAt().plusMinutes(1);
        tradeJpaRepository.incrementSearchRevision(id, updatedAt);
        entityManager.clear();
        current = tradeJpaRepository.findById(id).orElseThrow();
        assertThat(current.getSearchRevision()).isEqualTo(2L);
        assertThat(current.getUpdatedAt()).isEqualTo(updatedAt);

        tradeJpaRepository.delete(current);
        entityManager.flush();
        entityManager.clear();
        assertThat(tradeJpaRepository.findById(id)).isEmpty();
        assertThat(tradeJpaRepository.findDeletedSearchRevisions(List.of(id)))
                .singleElement().satisfies(deleted -> {
                    assertThat(deleted.getId()).isEqualTo(id);
                    assertThat(deleted.getSearchRevision()).isEqualTo(3L);
                });
    }

    @Test
    @DisplayName("채팅방이 있는 게시글도 삭제할 수 있고, 행은 남긴 채 조회에서만 제외한다")
    void softDeletesTradeReferencedByChatRoom() {
        // given
        Member owner = memberJpaRepository.save(Member.builder().nickname("owner").build());
        Member requester = memberJpaRepository.save(Member.builder().nickname("requester").build());
        Trade trade = tradeJpaRepository.save(Trade.builder().member(owner).title("가챠 교환").build());
        chatRoomJpaRepository.save(ChatRoom.create(trade.getId(), requester.getId()));
        entityManager.flush();

        // when
        tradeJpaRepository.delete(trade);
        entityManager.flush();
        entityManager.clear();

        // then
        assertThat(tradeJpaRepository.findById(trade.getId())).isEmpty();
        Object isDeleted = entityManager
                .createNativeQuery("SELECT is_deleted FROM trade WHERE id = :id")
                .setParameter("id", trade.getId())
                .getSingleResult();
        assertThat(isDeleted).isEqualTo(true);
    }

    @Test
    @DisplayName("증분 동기화는 수정 시각이 오래된 글도 최근에 삭제됐다면 포함한다")
    void findsRecentlyModifiedAndRecentlyDeletedTrades() {
        LocalDateTime since = LocalDateTime.now().minusHours(1).withNano(0);
        LocalDateTime beforeSince = since.minusSeconds(1);
        Member owner = memberJpaRepository.save(Member.builder().nickname("sync-owner").build());
        Trade modified = tradeJpaRepository.save(Trade.builder().member(owner).title("수정된 교환글").build());
        Trade deleted = tradeJpaRepository.save(Trade.builder().member(owner).title("최근 삭제된 교환글").build());
        Trade oldTrade = tradeJpaRepository.save(Trade.builder().member(owner).title("변경 없는 교환글").build());
        Trade oldDeleted = tradeJpaRepository.save(Trade.builder().member(owner).title("오래전에 삭제된 교환글").build());
        tradeJpaRepository.delete(deleted);
        tradeJpaRepository.delete(oldDeleted);
        entityManager.flush();

        entityManager.createNativeQuery("UPDATE trade SET updated_at = :since WHERE id = :id")
                .setParameter("since", since)
                .setParameter("id", modified.getId())
                .executeUpdate();
        entityManager.createNativeQuery("UPDATE trade SET updated_at = :beforeSince WHERE id IN (:deletedId, :oldId)")
                .setParameter("beforeSince", beforeSince)
                .setParameter("deletedId", deleted.getId())
                .setParameter("oldId", oldTrade.getId())
                .executeUpdate();
        entityManager.createNativeQuery("UPDATE trade SET deleted_at = :beforeSince WHERE id = :id")
                .setParameter("beforeSince", beforeSince)
                .setParameter("id", oldDeleted.getId())
                .executeUpdate();
        entityManager.clear();

        assertThat(tradeJpaRepository.findIdsModifiedAfter(since))
                .containsSubsequence(modified.getId(), deleted.getId())
                .doesNotContain(oldTrade.getId(), oldDeleted.getId());
        assertThat(tradeJpaRepository.findById(deleted.getId())).isEmpty();
    }
}
