package com.gachi.gacha.server.store.domain.exception;

import com.gachi.gacha.server.common.exception.ErrorCode;
import com.gachi.gacha.server.common.exception.InvalidValueException;

public class StoreIdCountExceededException extends InvalidValueException {

    public StoreIdCountExceededException() {
        super(ErrorCode.STORE_ID_COUNT_EXCEEDED);
    }
}
