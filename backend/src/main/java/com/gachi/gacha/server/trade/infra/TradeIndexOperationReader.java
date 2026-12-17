package com.gachi.gacha.server.trade.infra;

import co.elastic.clients.elasticsearch._types.VersionType;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import com.gachi.gacha.server.trade.domain.Trade;
import com.gachi.gacha.server.trade.domain.TradeImage;
import com.gachi.gacha.server.trade.domain.TradeImageJpaRepository;
import com.gachi.gacha.server.trade.domain.TradeJpaRepository;
import com.gachi.gacha.server.trade.infra.dto.TradeDocument;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 색인할 거래를 DB에서 읽어 ES 요청으로 바꾼다. 트랜잭션 안에서 실행되므로 여기서 ES를 호출하지 않는다.
 */
@Component
@RequiredArgsConstructor
public class TradeIndexOperationReader {

    private final TradeJpaRepository tradeJpaRepository;
    private final TradeImageJpaRepository tradeImageJpaRepository;

    @Value("${elasticsearch.index.trade}")
    private String INDEX;

    // 기본은 false. 새 인덱스를 만들어 연결할 때 켠다. 버전 없이 쓰던 인덱스에서 켜면 새 수정이 거절될 수 있다.
    @Value("${elasticsearch.trade.versioned-writes:false}")
    private boolean versionedWritesEnabled;

    public boolean isVersionedWritesEnabled() {
        return versionedWritesEnabled;
    }

    // 거래, 이미지, 삭제 버전을 같은 DB 스냅샷에서 읽어야 문서 내용과 버전이 일치한다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<BulkOperation> read(final List<Long> tradeIds) {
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
        return operations;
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
        // 문서를 지우면 ES가 버전을 잊어 늦게 도착한 이전 글이 되살아날 수 있다. 삭제도 버전을 붙여 표시로 남긴다.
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

    private Map<Long, String> findThumbnails(final List<Long> tradeIds) {
        return tradeImageJpaRepository.findFirstImagesByTradeIdIn(tradeIds).stream()
                .collect(Collectors.toMap(
                        image -> image.getTrade().getId(),
                        TradeImage::getImageUrl,
                        (first, second) -> first
                ));
    }
}
