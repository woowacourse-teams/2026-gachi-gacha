package com.gachi.gacha.server.trade.infra;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.VersionType;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem;
import com.gachi.gacha.server.common.exception.ErrorCode;
import com.gachi.gacha.server.trade.domain.Trade;
import com.gachi.gacha.server.trade.domain.TradeImage;
import com.gachi.gacha.server.trade.domain.TradeImageJpaRepository;
import com.gachi.gacha.server.trade.domain.TradeJpaRepository;
import com.gachi.gacha.server.trade.domain.exception.TradeIndexingException;
import com.gachi.gacha.server.trade.infra.dto.TradeDocument;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class TradeIndexService {

    private static final int BATCH_SIZE = 500;

    private final ElasticsearchClient esClient;
    private final TradeJpaRepository tradeJpaRepository;
    private final TradeImageJpaRepository tradeImageJpaRepository;

    @Value("${elasticsearch.index.trade}")
    private String INDEX;

    @Value("${elasticsearch.trade.versioned-writes:false}")
    private boolean versionedWritesEnabled;

    public boolean isVersionedWritesEnabled() {
        return versionedWritesEnabled;
    }

    // 거래, 이미지, 삭제 버전을 같은 DB 스냅샷에서 읽어야 문서 내용과 버전이 일치한다.
    public void indexAll(final List<Long> tradeIds) throws IOException {
        if (tradeIds.isEmpty()) {
            return;
        }
        List<Trade> trades = tradeJpaRepository.findByIdsWithCategories(tradeIds);
        Map<Long, String> thumbnails = findThumbnails(tradeIds);

        List<BulkOperation> operations = new ArrayList<>();
        Set<Long> found = new HashSet<>();

        for (Trade trade : trades) {
            found.add(trade.getId());
            TradeDocument doc = TradeDocument.of(trade, thumbnails.get(trade.getId()));
            operations.add(indexOperation(trade.getId(), trade.getSearchRevision(), doc));
        }
        List<Long> missingIds = tradeIds.stream().filter(id -> !found.contains(id)).toList();
        operations.addAll(deletionOperations(missingIds));
        if (operations.isEmpty()) {
            return;
        }
        BulkResponse response = esClient.bulk(BulkRequest.of(b -> b.operations(operations)));
        if (!response.errors()) {
            return;
        }
        List<String> failed = response.items().stream()
                .filter(item -> item.error() != null && !isVersionConflict(item))
                .map(item -> item.id() + ":" + item.error().reason())
                .toList();
        if (!failed.isEmpty()) {
            log.error("ES bulk 색인 실패 index={} requested={} failed={} items={}",
                    INDEX, tradeIds.size(), failed.size(), failed.stream().limit(20).toList());
            throw new TradeIndexingException(ErrorCode.ELASTICSEARCH_INDEX_FAILED,
                    "ES bulk 색인 실패 count=" + failed.size() + " " + summarizeFailures(failed));
        }
    }

    private List<BulkOperation> deletionOperations(final List<Long> missingIds) {
        if (missingIds.isEmpty()) {
            return List.of();
        }
        if (!versionedWritesEnabled) {
            return missingIds.stream()
                    .map(id -> BulkOperation.of(op -> op.delete(d -> d.index(INDEX).id(id.toString()))))
                    .toList();
        }
        return tradeJpaRepository.findDeletedSearchRevisions(missingIds).stream()
                .map(deleted -> indexOperation(deleted.getId(), deleted.getSearchRevision(),
                        Map.of("tradeId", deleted.getId(), "deleted", true)))
                .toList();
    }

    private BulkOperation indexOperation(final long tradeId, final long revision, final Object document) {
        return BulkOperation.of(op -> op.index(i -> {
            i.index(INDEX).id(Long.toString(tradeId)).document(document);
            if (versionedWritesEnabled) {
                i.versionType(VersionType.External).version(revision);
            }
            return i;
        }));
    }

    private boolean isVersionConflict(final BulkResponseItem item) {
        return versionedWritesEnabled && item.status() == HttpStatus.CONFLICT.value()
                && "version_conflict_engine_exception".equals(item.error().type());
    }

    public void reindexAll() throws IOException {
        long lastId = 0;
        while (true) {
            List<Long> ids = versionedWritesEnabled
                    ? tradeJpaRepository.findIdsAfterIncludingDeleted(lastId, BATCH_SIZE)
                    : tradeJpaRepository.findIdsAfter(lastId, PageRequest.of(0, BATCH_SIZE));
            if (ids.isEmpty()) {
                return;
            }
            indexAll(ids);
            lastId = ids.getLast();
        }
    }

    private Map<Long, String> findThumbnails(final List<Long> tradeIds) {
        return tradeImageJpaRepository.findFirstImagesByTradeIdIn(tradeIds).stream()
                .collect(Collectors.toMap(
                        image -> image.getTrade().getId(),
                        TradeImage::getImageUrl,
                        (first, second) -> first
                ));
    }

    private String summarizeFailures(final List<String> failed) {
        return failed.stream().limit(20).collect(Collectors.joining(", "))
                + (failed.size() > 20 ? " ..." : "");
    }
}
