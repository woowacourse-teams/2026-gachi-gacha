package com.gachi.gacha.server.favorite.signal.domain;

public enum FavoriteSignalOutboxStatus {
    PENDING,
    DONE,
    /** 재시도를 모두 쓴 할 일. 같은 대상이 다시 바뀌거나 주기적인 재시도 때 PENDING 으로 돌아간다. */
    FAILED
}
