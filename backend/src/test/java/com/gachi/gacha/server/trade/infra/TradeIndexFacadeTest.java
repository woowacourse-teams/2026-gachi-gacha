package com.gachi.gacha.server.trade.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.VersionType;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem;
import co.elastic.clients.elasticsearch.core.bulk.OperationType;
import com.gachi.gacha.server.member.domain.Member;
import com.gachi.gacha.server.trade.domain.Trade;
import com.gachi.gacha.server.trade.domain.TradeImageJpaRepository;
import com.gachi.gacha.server.trade.domain.TradeJpaRepository;
import com.gachi.gacha.server.trade.domain.TradeJpaRepository.DeletedSearchRevision;
import com.gachi.gacha.server.trade.domain.exception.TradeIndexingException;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

class TradeIndexFacadeTest {

    private static final String INDEX = "trades";

    private final ElasticsearchClient esClient = mock(ElasticsearchClient.class);
    private final TradeJpaRepository trades = mock(TradeJpaRepository.class);
    private final TradeImageJpaRepository images = mock(TradeImageJpaRepository.class);
    private final TradeIndexOperationReader operationReader = new TradeIndexOperationReader(trades, images);
    private final TradeIndexWriter indexWriter = new TradeIndexWriter(esClient);
    private final TradeIndexFacade indexer = new TradeIndexFacade(operationReader, indexWriter);

    @BeforeEach
    void configureIndex() throws IOException {
        ReflectionTestUtils.setField(indexWriter, "INDEX", INDEX);
        ReflectionTestUtils.setField(operationReader, "INDEX", INDEX);
        when(esClient.bulk(any(BulkRequest.class))).thenReturn(mock(BulkResponse.class));
    }

    @Test
    @DisplayName("버전 색인을 끄면 기존 방식으로 문서를 저장하고 삭제한다")
    void retainsUnversionedWritesByDefault() throws IOException {
        when(trades.findByIdsWithCategories(List.of(1L, 2L))).thenReturn(List.of(activeTrade()));

        indexer.indexAll(List.of(1L, 2L));

        assertThat(bulkOperations()).satisfiesExactly(
                operation -> assertThat(operation.index()).satisfies(index -> {
                    assertThat(index.index()).isEqualTo(INDEX);
                    assertThat(index.version()).isNull();
                }),
                operation -> assertThat(operation.delete().index()).isEqualTo(INDEX));
    }

    @Test
    @DisplayName("하나의 인덱스에 활성 거래와 삭제 표시를 각각 DB 버전으로 기록한다")
    void writesVersionedDocumentsAndDeletionMarkers() throws IOException {
        ReflectionTestUtils.setField(operationReader, "versionedWritesEnabled", true);
        when(trades.findByIdsWithCategories(List.of(1L, 2L))).thenReturn(List.of(activeTrade()));
        DeletedSearchRevision deleted = mock(DeletedSearchRevision.class);
        when(deleted.getId()).thenReturn(2L);
        when(deleted.getSearchRevision()).thenReturn(9L);
        when(trades.findDeletedSearchRevisions(List.of(2L))).thenReturn(List.of(deleted));

        indexer.indexAll(List.of(1L, 2L));

        assertThat(bulkOperations()).satisfiesExactly(
                operation -> assertVersionedIndexOperation(operation, "1", 7L),
                operation -> {
                    assertVersionedIndexOperation(operation, "2", 9L);
                    assertThat(operation.index().document()).isEqualTo(Map.of("tradeId", 2L, "deleted", true));
                });
    }

    @Test
    @DisplayName("이전 외부 버전의 충돌은 허용하고 다른 bulk 실패는 보고한다")
    void ignoresOnlyExpectedVersionConflicts() throws IOException {
        ReflectionTestUtils.setField(operationReader, "versionedWritesEnabled", true);
        when(trades.findByIdsWithCategories(List.of(1L))).thenReturn(List.of(activeTrade()));
        BulkResponseItem conflict = BulkResponseItem.of(item -> item.operationType(OperationType.Index)
                .index(INDEX).id("1").status(HttpStatus.CONFLICT.value())
                .error(error -> error.type("version_conflict_engine_exception").reason("older revision")));
        BulkResponseItem badMapping = BulkResponseItem.of(item -> item.operationType(OperationType.Index)
                .index(INDEX).id("1").status(HttpStatus.BAD_REQUEST.value())
                .error(error -> error.type("mapper_parsing_exception").reason("mapping failure")));
        when(esClient.bulk(any(BulkRequest.class))).thenReturn(
                BulkResponse.of(response -> response.errors(true).took(1).items(conflict)),
                BulkResponse.of(response -> response.errors(true).took(1).items(badMapping)));

        assertThatCode(() -> indexer.indexAll(List.of(1L))).doesNotThrowAnyException();
        assertThatThrownBy(() -> indexer.indexAll(List.of(1L)))
                .isInstanceOf(TradeIndexingException.class).hasMessageContaining("mapping failure");
    }

    private void assertVersionedIndexOperation(final BulkOperation operation, final String id, final long revision) {
        assertThat(operation.index()).satisfies(index -> {
            assertThat(index.index()).isEqualTo(INDEX);
            assertThat(index.id()).isEqualTo(id);
            assertThat(index.version()).isEqualTo(revision);
            assertThat(index.versionType()).isEqualTo(VersionType.External);
        });
    }

    private List<BulkOperation> bulkOperations() throws IOException {
        ArgumentCaptor<BulkRequest> captor = ArgumentCaptor.forClass(BulkRequest.class);
        verify(esClient).bulk(captor.capture());
        return captor.getValue().operations();
    }

    private Trade activeTrade() {
        Trade trade = Trade.builder()
                .id(1L)
                .member(Member.builder().id(2L).build())
                .title("가챠 교환")
                .build();
        ReflectionTestUtils.setField(trade, "searchRevision", 7L);
        return trade;
    }
}
