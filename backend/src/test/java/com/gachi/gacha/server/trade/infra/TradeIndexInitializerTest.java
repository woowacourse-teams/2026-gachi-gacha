package com.gachi.gacha.server.trade.infra;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.indices.DeleteIndexRequest;
import co.elastic.clients.elasticsearch.indices.ElasticsearchIndicesClient;
import co.elastic.clients.elasticsearch.indices.ExistsRequest;
import co.elastic.clients.transport.endpoints.BooleanResponse;
import co.elastic.clients.util.ObjectBuilder;
import com.gachi.gacha.server.trade.domain.TradeJpaRepository;
import java.io.IOException;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.InOrder;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

class TradeIndexInitializerTest {

    private final ElasticsearchClient esClient = mock(ElasticsearchClient.class);
    private final ElasticsearchIndicesClient indices = mock(ElasticsearchIndicesClient.class);
    private final TradeIndexService indexService = mock(TradeIndexService.class);
    private final TradeJpaRepository trades = mock(TradeJpaRepository.class);
    private final TradeIndexInitializer initializer = new TradeIndexInitializer(indexService, esClient, trades);

    @BeforeEach
    void setUp() throws IOException {
        ReflectionTestUtils.setField(initializer, "INDEX", "trades");
        when(esClient.indices()).thenReturn(indices);
        stubIndexExists(false);
        when(trades.findIdsAfter(eq(0L), any(Pageable.class))).thenReturn(List.of(1L, 2L));
        when(trades.findIdsAfter(eq(2L), any(Pageable.class))).thenReturn(List.of(3L));
        when(trades.findIdsAfter(eq(3L), any(Pageable.class))).thenReturn(List.of());
    }

    @Test
    @DisplayName("인덱스가 없으면 배치마다 색인 서비스를 따로 호출해 트랜잭션을 나눈다")
    void indexesEachBatchThroughTheTransactionalService() throws IOException {
        initializer.initialize();

        InOrder order = inOrder(indexService);
        order.verify(indexService).indexAll(List.of(1L, 2L));
        order.verify(indexService).indexAll(List.of(3L));
        verifyIndexDeleted(false);
    }

    @Test
    @DisplayName("버전 색인을 사용하면 삭제된 거래도 전체 색인 대상에 포함한다")
    void includesDeletedTradesWhenVersionedWritesAreEnabled() throws IOException {
        when(indexService.isVersionedWritesEnabled()).thenReturn(true);
        when(trades.findIdsAfterIncludingDeleted(0L, 500)).thenReturn(List.of(1L, 2L));
        when(trades.findIdsAfterIncludingDeleted(2L, 500)).thenReturn(List.of());

        initializer.initialize();

        verify(indexService).indexAll(List.of(1L, 2L));
        verify(trades, never()).findIdsAfter(any(Long.class), any(Pageable.class));
    }

    @Test
    @DisplayName("중간 배치가 실패하면 멈추고 만들던 인덱스를 삭제한다")
    void deletesTheIndexWhenABatchFails() throws IOException {
        doThrow(new IOException("bulk 실패")).when(indexService).indexAll(List.of(1L, 2L));

        initializer.initialize();

        verify(indexService, never()).indexAll(List.of(3L));
        verifyIndexDeleted(true);
    }

    @Test
    @DisplayName("인덱스가 이미 있으면 전체 색인을 하지 않는다")
    void skipsWhenTheIndexExists() throws IOException {
        stubIndexExists(true);

        initializer.initialize();

        verify(indexService, never()).indexAll(anyList());
    }

    private void stubIndexExists(final boolean exists) throws IOException {
        when(indices.exists(ArgumentMatchers.<Function<ExistsRequest.Builder, ObjectBuilder<ExistsRequest>>>any()))
                .thenReturn(new BooleanResponse(exists));
    }

    private void verifyIndexDeleted(final boolean deleted) throws IOException {
        verify(indices, deleted ? times(1) : never())
                .delete(ArgumentMatchers.<Function<DeleteIndexRequest.Builder, ObjectBuilder<DeleteIndexRequest>>>any());
    }
}
