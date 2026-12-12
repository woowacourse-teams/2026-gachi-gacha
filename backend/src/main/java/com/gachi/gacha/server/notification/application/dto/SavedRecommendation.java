package com.gachi.gacha.server.notification.application.dto;

import com.gachi.gacha.server.favorite.signal.application.dto.TradeFavoriteCandidate;

public record SavedRecommendation(
        TradeFavoriteCandidate candidate,
        NotificationInfo notification
) {
}
