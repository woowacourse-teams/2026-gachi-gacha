package com.gachi.gacha.server.store.presentation.dto;

import com.gachi.gacha.server.store.application.dto.StoreSummaryInfo;
import lombok.Builder;

@Builder
public record StoreSummaryResponse(
        Long storeId,
        String name,
        String thumbnailUrl,
        String address
) {
    public static StoreSummaryResponse from(StoreSummaryInfo storeSummaryInfo) {
        return StoreSummaryResponse.builder()
                .storeId(storeSummaryInfo.storeId())
                .name(storeSummaryInfo.name())
                .thumbnailUrl(storeSummaryInfo.thumbnailUrl())
                .address(storeSummaryInfo.address())
                .build();
    }
}
