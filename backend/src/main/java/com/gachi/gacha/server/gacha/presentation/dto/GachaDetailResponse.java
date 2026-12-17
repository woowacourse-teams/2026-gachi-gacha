package com.gachi.gacha.server.gacha.presentation.dto;

import com.gachi.gacha.server.gacha.application.dto.GachaInfo;
import com.gachi.gacha.server.gacha.domain.CollectionSource;
import java.time.LocalDateTime;
import java.util.List;
import lombok.Builder;

@Builder
public record GachaDetailResponse(
        Long gachaId,
        String name,
        String caption,
        String thumbnailUrl,
        String productCode,
        List<String> categories,
        CollectionSource source,
        boolean favorite,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    public static GachaDetailResponse of(final GachaInfo gachaInfo, final boolean favorite) {
        return GachaDetailResponse.builder()
                .gachaId(gachaInfo.gachaId())
                .name(gachaInfo.name())
                .caption(gachaInfo.caption())
                .thumbnailUrl(gachaInfo.thumbnailUrl())
                .productCode(gachaInfo.productCode())
                .categories(gachaInfo.categories())
                .source(gachaInfo.source())
                .favorite(favorite)
                .createdAt(gachaInfo.createdAt())
                .updatedAt(gachaInfo.updatedAt())
                .build();
    }
}
