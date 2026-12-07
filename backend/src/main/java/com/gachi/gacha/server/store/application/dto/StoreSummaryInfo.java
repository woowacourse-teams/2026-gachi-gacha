package com.gachi.gacha.server.store.application.dto;

import com.gachi.gacha.server.store.domain.Store;
import lombok.Builder;

@Builder
public record StoreSummaryInfo(
        Long storeId,
        String name,
        String thumbnailUrl,
        String address
) {
    public static StoreSummaryInfo from(Store store) {
        return StoreSummaryInfo.builder()
                .storeId(store.getId())
                .name(store.getName())
                .thumbnailUrl(store.getThumbnailUrl())
                .address(store.getAddress())
                .build();
    }
}
