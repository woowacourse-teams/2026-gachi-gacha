package com.gachi.gacha.server.trade.infra;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.VersionType;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem;
import co.elastic.clients.elasticsearch.core.bulk.OperationType;
import com.gachi.gacha.server.trade.domain.exception.TradeIndexingException;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class TradeIndexWriterTest {

    private final ElasticsearchClient esClient = mock(ElasticsearchClient.class);
    private final TradeIndexWriter writer = new TradeIndexWriter(esClient);

    @Test
    @DisplayName("DB 버전을 붙인 요청의 충돌은 넘기고 버전 없이 보낸 요청의 충돌은 실패로 보고한다")
    void reportsOnlyUnversionedConflicts() throws IOException {
        BulkOperation versioned = BulkOperation.of(op -> op.index(i -> i.index("trades").id("1")
                .versionType(VersionType.External).version(7L).document(Map.of())));
        BulkOperation unversioned = BulkOperation.of(op -> op.index(i -> i.index("trades").id("2").document(Map.of())));
        when(esClient.bulk(any(BulkRequest.class))).thenReturn(BulkResponse.of(
                response -> response.errors(true).took(1).items(conflict("1"), conflict("2"))));

        assertThatThrownBy(() -> writer.write(List.of(versioned, unversioned)))
                .isInstanceOf(TradeIndexingException.class)
                .hasMessageContaining("count=1 2:conflict");
    }

    private BulkResponseItem conflict(final String id) {
        return BulkResponseItem.of(item -> item.operationType(OperationType.Index)
                .index("trades").id(id).status(HttpStatus.CONFLICT.value())
                .error(error -> error.type("version_conflict_engine_exception").reason("conflict")));
    }
}
