package com.gachi.gacha.server.trade.infra;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.gachi.gacha.server.trade.domain.TradeJpaRepository;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class TradeIndexInitializer {

    private static final int BATCH_SIZE = 500;

    @Value("${elasticsearch.index.trade}")
    private String INDEX;

    private final TradeIndexService indexService;
    private final ElasticsearchClient esClient;
    private final TradeJpaRepository tradeJpaRepository;

    @Async
    @EventListener(ApplicationReadyEvent.class)
    public void initialize() {
        try {
            if (isIndexExists()) {
                return;
            }
            createIndex();
            log.info("trade 인덱스 생성 완료, 전체 색인 시작");
            reindexOrRollbackIndex();
        } catch (Exception e) {
            log.error("trade 인덱스 초기화 실패. 애플리케이션은 계속 기동됩니다.", e);
        }
    }

    private boolean isIndexExists() throws IOException {
        return esClient.indices().exists(request -> request.index(INDEX)).value();
    }

    private void createIndex() throws IOException {
        try (InputStream indexJson = new ClassPathResource("elastic/trade-index.json").getInputStream()) {
            esClient.indices().create(request -> request.index(INDEX).withJson(indexJson));
        }
    }

    private void reindexOrRollbackIndex() throws IOException {
        try {
            reindexAll();
        } catch (Exception e) {
            rollbackIndex(e);
            throw e;
        }
    }

    // 배치마다 트랜잭션을 나눠야 조회한 엔티티가 전체 색인이 끝날 때까지 메모리에 쌓이지 않는다.
    private void reindexAll() throws IOException {
        long lastId = 0;
        while (true) {
            List<Long> ids = findNextIds(lastId);
            if (ids.isEmpty()) {
                return;
            }
            indexService.indexAll(ids);
            lastId = ids.getLast();
        }
    }

    private List<Long> findNextIds(final long lastId) {
        if (indexService.isVersionedWritesEnabled()) {
            return tradeJpaRepository.findIdsAfterIncludingDeleted(lastId, BATCH_SIZE);
        }
        return tradeJpaRepository.findIdsAfter(lastId, PageRequest.of(0, BATCH_SIZE));
    }

    private void rollbackIndex(final Exception e) {
        try {
            esClient.indices().delete(request -> request.index(INDEX));
            log.warn("trade 전체 색인 실패로 인덱스를 삭제했습니다. 다음 기동에서 다시 생성합니다. index={}", INDEX);
        } catch (Exception deleteEx) {
            log.error("trade 인덱스 롤백 삭제 실패. 불완전한 인덱스가 남아 다음 기동에서 재색인되지 않습니다. index={}",
                    INDEX, deleteEx);
            e.addSuppressed(deleteEx);
        }
    }
}
