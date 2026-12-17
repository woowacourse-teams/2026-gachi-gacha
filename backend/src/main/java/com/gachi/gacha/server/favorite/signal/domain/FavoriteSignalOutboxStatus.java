package com.gachi.gacha.server.favorite.signal.domain;

public enum FavoriteSignalOutboxStatus {
    PENDING,
    DONE,
    /** 재시도를 모두 쓴 할 일. 같은 대상이 다시 바뀌면 PENDING 으로 돌아간다. */
    FAILED
}
