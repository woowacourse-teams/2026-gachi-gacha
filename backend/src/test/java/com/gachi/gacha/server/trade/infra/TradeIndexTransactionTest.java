package com.gachi.gacha.server.trade.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import com.gachi.gacha.server.member.domain.Member;
import com.gachi.gacha.server.member.domain.MemberJpaRepository;
import com.gachi.gacha.server.member.domain.auth.vo.OauthId;
import com.gachi.gacha.server.member.domain.auth.vo.OauthProviderType;
import com.gachi.gacha.server.trade.domain.Trade;
import com.gachi.gacha.server.trade.domain.TradeImage;
import com.gachi.gacha.server.trade.domain.TradeImageJpaRepository;
import com.gachi.gacha.server.trade.domain.TradeJpaRepository;
import com.gachi.gacha.server.trade.infra.dto.TradeDocument;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 거래 색인이 DB 조회와 ES 호출을 나누는지 실제 트랜잭션으로 검증한다.
 *
 * <p>테스트에 트랜잭션을 걸면 색인이 그 트랜잭션에 참여하므로, 데이터는 직접 만들고 지운다.
 */
@SpringBootTest
class TradeIndexTransactionTest {

    @Autowired
    private TradeIndexFacade indexFacade;

    @Autowired
    private TradeIndexOperationReader operationReader;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private MemberJpaRepository memberJpaRepository;

    @Autowired
    private TradeJpaRepository tradeJpaRepository;

    @MockitoSpyBean
    private TradeImageJpaRepository tradeImageJpaRepository;

    @MockitoSpyBean
    private ElasticsearchClient esClient;

    private Long memberId;
    private Long tradeId;

    @BeforeEach
    void setUp() {
        newTransaction().executeWithoutResult(status -> {
            Member member = memberJpaRepository.save(Member.builder()
                    .oauthId(new OauthId("trade-index-" + UUID.randomUUID(), OauthProviderType.KAKAO))
                    .oauthUsername("trade-index-oauth")
                    .nickname("색인")
                    .build());
            memberId = member.getId();
            tradeId = tradeJpaRepository.save(Trade.builder().member(member).title("교환글").build()).getId();
        });
    }

    @AfterEach
    void tearDown() {
        newTransaction().executeWithoutResult(status -> {
            tradeImageJpaRepository.deleteAllInBatch(imagesOfTrade());
            tradeJpaRepository.deleteAllByIdInBatch(List.of(tradeId));
            memberJpaRepository.deleteAllByIdInBatch(List.of(memberId));
        });
    }

    @Test
    @DisplayName("ES에 색인을 요청할 때는 트랜잭션이 끝나 DB 커넥션을 잡고 있지 않다")
    void releasesConnectionBeforeCallingElasticsearch() throws IOException {
        Thread caller = Thread.currentThread();
        List<Boolean> holdsConnection = new ArrayList<>();
        doAnswer(invocation -> {
            // 스케줄러가 같은 시각에 색인을 요청할 수 있어 이 테스트의 호출만 기록한다.
            if (Thread.currentThread() == caller) {
                holdsConnection.add(TransactionSynchronizationManager.isActualTransactionActive()
                        || TransactionSynchronizationManager.hasResource(dataSource));
            }
            return BulkResponse.of(response -> response.errors(false).took(1).items(List.of()));
        }).when(esClient).bulk(any(BulkRequest.class));

        indexFacade.indexAll(List.of(tradeId));

        assertThat(holdsConnection).containsExactly(false);
    }

    @Test
    @DisplayName("거래를 읽은 뒤 다른 트랜잭션이 이미지를 추가해도 같은 스냅샷으로 문서를 만든다")
    void readsTradeAndImagesFromSameSnapshot() {
        Thread caller = Thread.currentThread();
        // 리포지토리는 인터페이스라 callRealMethod를 쓸 수 없어, 실제 리포지토리로 넘기는 기본 동작을 사용한다.
        Answer<?> realRepository = mockingDetails(tradeImageJpaRepository)
                .getMockCreationSettings().getDefaultAnswer();
        doAnswer(invocation -> {
            if (Thread.currentThread() == caller) {
                addImageInNewTransaction();
            }
            return realRepository.answer(invocation);
        }).when(tradeImageJpaRepository).findFirstImagesByTradeIdIn(anyList());

        List<BulkOperation> operations = operationReader.read(List.of(tradeId));

        assertThat(imagesOfTrade()).hasSize(1);
        assertThat(operations).singleElement().satisfies(operation ->
                assertThat(((TradeDocument) operation.index().document()).thumbnailUrl()).isNull());
    }

    private void addImageInNewTransaction() {
        newTransaction().executeWithoutResult(status -> tradeImageJpaRepository.save(TradeImage.builder()
                .trade(tradeJpaRepository.getReferenceById(tradeId))
                .imageUrl("https://example.com/new.png")
                .build()));
    }

    private List<TradeImage> imagesOfTrade() {
        return tradeImageJpaRepository.findAll().stream()
                .filter(image -> image.getTrade().getId().equals(tradeId))
                .toList();
    }

    private TransactionTemplate newTransaction() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }
}
