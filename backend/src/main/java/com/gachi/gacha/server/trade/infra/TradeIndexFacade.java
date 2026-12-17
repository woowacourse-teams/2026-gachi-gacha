package com.gachi.gacha.server.trade.infra;

import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import java.io.IOException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 트랜잭션을 걸지 않는다. ES 응답을 기다리는 동안 DB 커넥션을 잡고 있지 않도록
 * TradeIndexOperationReader 의 짧은 읽기 트랜잭션이 끝난 뒤 ES에 색인을 요청한다.
 * 두 빈으로 나눠야 프록시를 거쳐 읽기 트랜잭션이 정상 적용된다.
 */
@Component
@RequiredArgsConstructor
public class TradeIndexFacade {

    private final TradeIndexOperationReader operationReader;
    private final TradeIndexWriter indexWriter;

    public boolean isVersionedWritesEnabled() {
        return operationReader.isVersionedWritesEnabled();
    }

    public void indexAll(final List<Long> tradeIds) throws IOException {
        if (tradeIds.isEmpty()) {
            return;
        }
        List<BulkOperation> operations = operationReader.read(tradeIds);
        indexWriter.write(operations);
    }
}
