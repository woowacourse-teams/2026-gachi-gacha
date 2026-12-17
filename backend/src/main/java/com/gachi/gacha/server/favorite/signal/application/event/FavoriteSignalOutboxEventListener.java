package com.gachi.gacha.server.favorite.signal.application.event;

import com.gachi.gacha.server.favorite.gacha.application.event.GachaFavoriteChangedEvent;
import com.gachi.gacha.server.favorite.signal.application.FavoriteSignalOutboxService;
import com.gachi.gacha.server.favorite.signal.domain.FavoriteType;
import com.gachi.gacha.server.favorite.store.application.event.StoreFavoriteChangedEvent;
import com.gachi.gacha.server.favorite.trade.application.event.TradeFavoriteChangedEvent;
import com.gachi.gacha.server.trade.application.event.TradeInferenceCompletedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 이벤트를 발행한 트랜잭션 안에서 신호 갱신 할 일을 저장한다.
 * 커밋 뒤나 다른 스레드에서 실행하면 그 사이 서버가 종료될 때 할 일이 사라지므로 동기 리스너를 쓴다.
 */
@Component
@RequiredArgsConstructor
public class FavoriteSignalOutboxEventListener {

    private final FavoriteSignalOutboxService outboxService;

    @EventListener
    public void handleTradeFavoriteChangedEvent(final TradeFavoriteChangedEvent event) {
        outboxService.enqueue(event.memberId(), FavoriteType.TRADE, event.tradeId());
    }

    @EventListener
    public void handleGachaFavoriteChangedEvent(final GachaFavoriteChangedEvent event) {
        outboxService.enqueue(event.memberId(), FavoriteType.GACHA, event.gachaId());
    }

    @EventListener
    public void handleStoreFavoriteChangedEvent(final StoreFavoriteChangedEvent event) {
        outboxService.enqueue(event.memberId(), FavoriteType.STORE, event.storeId());
    }

    @EventListener
    public void handleTradeInferenceCompletedEvent(final TradeInferenceCompletedEvent event) {
        outboxService.enqueueForAllTradeFavorites(event.tradeId());
    }
}
