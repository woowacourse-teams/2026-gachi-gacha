package com.gachi.gacha.server.trade.infra;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.VersionType;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem;
import com.gachi.gacha.server.common.exception.ErrorCode;
import com.gachi.gacha.server.trade.domain.exception.TradeIndexingException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * ES에 색인을 요청한다. DB 조회와 순서는 TradeIndexFacade 가 조율한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TradeIndexWriter {

    private final ElasticsearchClient esClient;

    @Value("${elasticsearch.index.trade}")
    private String INDEX;

    public void write(final List<BulkOperation> operations) throws IOException {
        if (operations.isEmpty()) {
            return;
        }
        BulkResponse response = esClient.bulk(BulkRequest.of(b -> b.operations(operations)));
        if (!response.errors()) {
            return;
        }
        List<String> failed = findFailures(operations, response.items());
        if (!failed.isEmpty()) {
            log.error("ES bulk 색인 실패 index={} requested={} failed={} items={}",
                    INDEX, operations.size(), failed.size(), failed.stream().limit(20).toList());
            throw new TradeIndexingException(ErrorCode.ELASTICSEARCH_INDEX_FAILED,
                    "ES bulk 색인 실패 count=" + failed.size() + " " + summarizeFailures(failed));
        }
    }

    // bulk 응답은 요청과 같은 순서로 온다.
    private List<String> findFailures(final List<BulkOperation> operations, final List<BulkResponseItem> items) {
        List<String> failed = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            BulkResponseItem item = items.get(i);
            if (item.error() != null && !isAlreadyUpToDate(operations.get(i), item)) {
                failed.add(item.id() + ":" + item.error().reason());
            }
        }
        return failed;
    }

    // DB 버전을 붙인 요청의 충돌은 ES에 같거나 더 최신인 문서가 있다는 뜻이다. 버전 없이 보낸 요청의 충돌은 실패다.
    private boolean isAlreadyUpToDate(final BulkOperation operation, final BulkResponseItem item) {
        return operation.isIndex() && operation.index().versionType() == VersionType.External
                && item.status() == HttpStatus.CONFLICT.value()
                && "version_conflict_engine_exception".equals(item.error().type());
    }

    private String summarizeFailures(final List<String> failed) {
        return failed.stream().limit(20).collect(Collectors.joining(", "))
                + (failed.size() > 20 ? " ..." : "");
    }
}
