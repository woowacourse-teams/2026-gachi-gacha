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
    public static StoreSummaryInfo of(final Store store, final String thumbnailUrl) {
        return StoreSummaryInfo.builder()
                .storeId(store.getId())
                .name(store.getName())
                .thumbnailUrl(thumbnailUrl)
                .address(store.getAddress())
                .build();
    }
}
