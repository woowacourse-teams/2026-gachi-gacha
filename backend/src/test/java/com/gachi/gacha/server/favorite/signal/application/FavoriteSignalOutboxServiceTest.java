package com.gachi.gacha.server.favorite.signal.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gachi.gacha.server.favorite.gacha.application.GachaFavoriteService;
import com.gachi.gacha.server.favorite.signal.domain.FavoriteSignalOutbox;
import com.gachi.gacha.server.favorite.signal.domain.FavoriteSignalOutboxJpaRepository;
import com.gachi.gacha.server.favorite.signal.domain.FavoriteSignalOutboxStatus;
import com.gachi.gacha.server.favorite.signal.domain.FavoriteType;
import com.gachi.gacha.server.favorite.store.application.StoreFavoriteService;
import com.gachi.gacha.server.favorite.trade.application.TradeFavoriteService;
import com.gachi.gacha.server.gacha.domain.Gacha;
import com.gachi.gacha.server.gacha.domain.GachaJpaRepository;
import com.gachi.gacha.server.member.domain.Member;
import com.gachi.gacha.server.member.domain.MemberJpaRepository;
import com.gachi.gacha.server.member.domain.auth.vo.OauthId;
import com.gachi.gacha.server.member.domain.auth.vo.OauthProviderType;
import com.gachi.gacha.server.store.domain.Store;
import com.gachi.gacha.server.store.domain.StoreJpaRepository;
import com.gachi.gacha.server.trade.application.TradeInferenceService;
import com.gachi.gacha.server.trade.domain.Trade;
import com.gachi.gacha.server.trade.domain.TradeJpaRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
class FavoriteSignalOutboxServiceTest {

    private static final long UNKNOWN_ID = Long.MAX_VALUE;

    @Autowired
    private FavoriteSignalOutboxService outboxService;

    @Autowired
    private FavoriteSignalOutboxJpaRepository outboxes;

    @Autowired
    private TradeFavoriteService tradeFavorites;

    @Autowired
    private GachaFavoriteService gachaFavorites;

    @Autowired
    private StoreFavoriteService storeFavorites;

    @Autowired
    private TradeInferenceService tradeInferences;

    @Autowired
    private MemberJpaRepository members;

    @Autowired
    private TradeJpaRepository trades;

    @Autowired
    private GachaJpaRepository gachas;

    @Autowired
    private StoreJpaRepository stores;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @Transactional
    @DisplayName("교환글, 가챠, 매장을 찜하면 대상마다 할 일이 하나씩 저장된다")
    void addFavorites_savesOneTaskPerTarget() {
        Member member = saveMember();
        Trade trade = saveTrade(member);
        Gacha gacha = gachas.save(Gacha.builder().name("할 일 테스트 가챠").build());
        Store store = stores.save(Store.builder()
                .name("할 일 테스트 매장").address("서울 마포구").latitude(37.5).longitude(126.9).build());

        tradeFavorites.add(member.getId(), trade.getId());
        gachaFavorites.add(member.getId(), gacha.getId());
        storeFavorites.add(member.getId(), store.getId());

        assertPending(findTask(member.getId(), FavoriteType.TRADE, trade.getId()), 1);
        assertPending(findTask(member.getId(), FavoriteType.GACHA, gacha.getId()), 1);
        assertPending(findTask(member.getId(), FavoriteType.STORE, store.getId()), 1);
    }

    @Test
    @Transactional
    @DisplayName("같은 글을 찜하고 취소하기를 반복해도 할 일은 한 행이고 revision만 오른다")
    void toggleFavorite_reusesSameTask() {
        Member member = saveMember();
        Trade trade = saveTrade(member);

        tradeFavorites.add(member.getId(), trade.getId());
        tradeFavorites.remove(member.getId(), trade.getId());
        tradeFavorites.add(member.getId(), trade.getId());

        assertPending(findTask(member.getId(), FavoriteType.TRADE, trade.getId()), 3);
    }

    @Test
    @Transactional
    @DisplayName("실패한 할 일도 찜이 다시 바뀌면 처음부터 시도한다")
    void changeAfterFailure_resetsTask() {
        Member member = saveMember();
        outboxService.enqueue(member.getId(), FavoriteType.TRADE, UNKNOWN_ID);
        jdbc.update("""
                update favorite_signal_outbox
                set status = 'FAILED', attempt_count = 5, last_error = 'timeout', processed_at = now()
                where member_id = ?
                """, member.getId());

        outboxService.enqueue(member.getId(), FavoriteType.TRADE, UNKNOWN_ID);

        assertPending(findTask(member.getId(), FavoriteType.TRADE, UNKNOWN_ID), 2);
    }

    @Test
    @Transactional
    @DisplayName("찜하지 않은 대상을 취소하면 할 일을 저장하지 않는다")
    void removeMissingFavorite_savesNothing() {
        Member member = saveMember();

        tradeFavorites.remove(member.getId(), UNKNOWN_ID);
        gachaFavorites.remove(member.getId(), UNKNOWN_ID);
        storeFavorites.remove(member.getId(), UNKNOWN_ID);

        assertThat(countTasks(member.getId())).isZero();
    }

    @Test
    @Transactional
    @DisplayName("교환글을 여러 번 추론해도 전체 회원 갱신 할 일은 한 행이다")
    void saveInference_reusesSameTaskForAllMembers() {
        Trade trade = saveTrade(saveMember());

        tradeInferences.save(trade.getId(), LocalDateTime.now(), Set.of("치이카와"), null);
        tradeInferences.save(trade.getId(), LocalDateTime.now(), Set.of("하치와레"), null);

        assertPending(findTask(null, FavoriteType.TRADE, trade.getId()), 2);
    }

    @Test
    @DisplayName("찜 저장이 롤백되면 할 일도 남지 않는다")
    void rollback_removesTask() {
        Long memberId = new TransactionTemplate(transactionManager).execute(status -> {
            Member member = saveMember();
            Trade trade = saveTrade(member);
            tradeFavorites.add(member.getId(), trade.getId());
            assertThat(countTasks(member.getId())).isEqualTo(1);
            status.setRollbackOnly();
            return member.getId();
        });

        assertThat(countTasks(memberId)).isZero();
    }

    @Test
    @DisplayName("진행 중인 트랜잭션이 없으면 할 일을 저장하지 않고 예외를 던진다")
    void enqueueWithoutTransaction_throws() {
        assertThatThrownBy(() -> outboxService.enqueue(1L, FavoriteType.TRADE, UNKNOWN_ID))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    private FavoriteSignalOutbox findTask(final Long memberId, final FavoriteType type, final Long targetId) {
        entityManager.clear();
        List<FavoriteSignalOutbox> tasks = outboxes.findAll().stream()
                .filter(task -> Objects.equals(task.getMemberId(), memberId))
                .filter(task -> task.getFavoriteType() == type && task.getTargetId().equals(targetId))
                .toList();
        assertThat(tasks).hasSize(1);
        return tasks.getFirst();
    }

    private void assertPending(final FavoriteSignalOutbox task, final long revision) {
        assertThat(task.getStatus()).isEqualTo(FavoriteSignalOutboxStatus.PENDING);
        assertThat(task.getRevision()).isEqualTo(revision);
        assertThat(task.getAttemptCount()).isZero();
        assertThat(task.getNextAttemptAt()).isBeforeOrEqualTo(LocalDateTime.now());
        assertThat(task.getLastError()).isNull();
        assertThat(task.getProcessedAt()).isNull();
    }

    private Integer countTasks(final Long memberId) {
        return jdbc.queryForObject(
                "select count(*) from favorite_signal_outbox where member_id = ?", Integer.class, memberId);
    }

    private Member saveMember() {
        return members.save(Member.builder()
                .oauthId(new OauthId(UUID.randomUUID().toString(), OauthProviderType.KAKAO))
                .nickname("outbox-user")
                .build());
    }

    private Trade saveTrade(final Member author) {
        return trades.save(Trade.builder().member(author).title("할 일 저장 테스트").build());
    }
}
