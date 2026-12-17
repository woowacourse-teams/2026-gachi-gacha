package com.gachi.gacha.server.common.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum ErrorCode {

    // Common
    INVALID_INPUT_VALUE(HttpStatus.BAD_REQUEST, "CE001", "유효하지 않은 입력값입니다."),
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "CE002", "지원하지 않는 HTTP 메서드입니다."),
    INTERNAL_SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "CE003", "서버 내부 오류가 발생했습니다."),
    INVALID_PAGE_REQUEST(HttpStatus.BAD_REQUEST, "CE004", "유효하지 않은 페이지 요청입니다."),
    UNAUTHORIZATION_TOKEN(HttpStatus.UNAUTHORIZED, "CE005", "유효하지 않은 토큰입니다."),

    // Gacha
    GACHA_NOT_FOUND(HttpStatus.NOT_FOUND, "GE001", "존재하지 않는 가챠입니다."),
    INVALID_GACHA_POLICY(HttpStatus.BAD_REQUEST, "GE002", "유효하지 않은 가챠 정책입니다."),

    // Gacha Image
    GACHA_IMAGE_NOT_FOUND(HttpStatus.NOT_FOUND, "GIE01", "존재하지 않는 가챠 사진입니다."),
    INVALID_GACHA_IMAGE_POLICY(HttpStatus.BAD_REQUEST, "GIE02", "유효하지 않은 가챠 사진입니다."),

    // Store
    STORE_NOT_FOUND(HttpStatus.NOT_FOUND, "SE001", "존재하지 않는 매장입니다."),
    INVALID_STORE_POLICY(HttpStatus.BAD_REQUEST, "SE002", "유효하지 않은 매장 정보입니다."),
    INVALID_NEARBY_REQUEST(HttpStatus.BAD_REQUEST, "SE003", "유효하지 않은 주변 매장 조회 요청입니다."),
    STORE_ID_COUNT_EXCEEDED(HttpStatus.BAD_REQUEST, "SE004", "한 번에 조회할 수 있는 매장 개수를 초과했습니다."),

    // Store Image
    STORE_IMAGE_NOT_FOUND(HttpStatus.NOT_FOUND, "SIE01", "존재하지 않는 매장 사진입니다."),
    INVALID_STORE_IMAGE_POLICY(HttpStatus.BAD_REQUEST, "SIE02", "유효하지 않은 매장 사진입니다."),

    // S3
    S3_IMAGE_INVALID_POLICY(HttpStatus.BAD_REQUEST, "S3E01", "지원하지 않는 이미지 형식입니다."),
    S3_IMAGE_READ_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "S3E02", "이미지 파일을 읽는 중 오류가 발생했습니다."),
    S3_UPLOAD_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "S3E03", "파일 업로드 중 오류가 발생했습니다."),
    S3_DELETE_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "S3E04", "파일 삭제 중 오류가 발생했습니다."),
    S3_MOVE_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "S3E05", "파일을 휴지통으로 이동하는 중 오류가 발생했습니다."),

    // File
    FILE_COUNT_EXCEEDED(HttpStatus.BAD_REQUEST, "FE001", "한 번에 업로드할 수 있는 파일 개수를 초과했습니다."),

    // Member
    UNSUPPORTED_TYPE_ERROR(HttpStatus.BAD_REQUEST, "AUE01", "지원하지 않는 소셜 로그인 타입입니다."),
    MEMBER_NOT_FOUND(HttpStatus.NOT_FOUND, "AUE02", "존재하지 않는 사용자입니다."),
    INVALID_OAUTH_STATE(HttpStatus.BAD_REQUEST, "AUE03", "로그인 요청이 유효하지 않습니다. 다시 로그인해주세요."),
    OAUTH_AUTHENTICATION_DENIED(HttpStatus.UNAUTHORIZED, "AUE04", "로그인이 취소되었거나 실패했습니다. 다시 시도해주세요."),
    INVALID_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "AUE05", "유효하지 않은 refresh token입니다."),
    EXPIRED_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "AUE06", "만료된 refresh token입니다."),
    REUSED_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "AUE07", "이미 사용된 refresh token입니다. 다시 로그인해 주세요."),

    // Member Block
    SELF_BLOCK_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "BLE001", "자기 자신은 차단할 수 없습니다."),
    BLOCKED_CHAT_NOT_ALLOWED(HttpStatus.FORBIDDEN, "BLE002", "대화를 진행할 수 없습니다."),
    
    // Chat
    CHAT_MEMBER_NOT_FOUND(HttpStatus.NOT_FOUND, "CHE001", "채팅 상대방 정보를 찾을 수 없습니다."),
    SELF_CHAT_NOT_ALLOWED(HttpStatus.FORBIDDEN, "CHE002", "본인의 교환 게시글에는 채팅을 요청할 수 없습니다."),
    CHAT_ROOM_ALREADY_EXISTS(HttpStatus.CONFLICT, "CHE003", "이미 생성된 채팅방입니다."),
    CHAT_ROOM_NOT_FOUND(HttpStatus.NOT_FOUND, "CHE004", "존재하지 않는 채팅방입니다."),
    CHAT_ROOM_ACCESS_DENIED(HttpStatus.FORBIDDEN, "CHE005", "채팅방에 접근할 권한이 없습니다."),
    INVALID_READ_SEQUENCE(HttpStatus.BAD_REQUEST, "CHE006", "유효하지 않은 읽음 메시지 sequence 입니다"),
    INVALID_CHAT_MESSAGE(HttpStatus.BAD_REQUEST, "CHE007", "유효하지 않은 채팅 메시지입니다."),
    CHAT_PARTNER_WITHDRAWN(HttpStatus.FORBIDDEN, "CHE008", "탈퇴한 사용자와는 채팅할 수 없습니다."),
    CHAT_TRADE_DELETED(HttpStatus.FORBIDDEN, "CHE009", "삭제된 게시글의 채팅방에는 메시지를 보낼 수 없습니다."),

    // Notification
    NOTIFICATION_NOT_FOUND(HttpStatus.NOT_FOUND, "NTE001", "존재하지 않는 알림입니다."),

    // Category
    CATEGORY_NOT_FOUND(HttpStatus.NOT_FOUND, "CAE01", "존재하지 않는 카테고리입니다."),

    // Trade
    TRADE_NOT_FOUND(HttpStatus.NOT_FOUND, "TE001", "존재하지 않는 교환 게시글입니다."),
    INVALID_TRADE_POLICY(HttpStatus.BAD_REQUEST, "TE002", "유효하지 않은 교환 게시글 정보입니다."),
    TRADE_ACCESS_DENIED(HttpStatus.FORBIDDEN, "TE003", "본인이 작성한 교환 게시글만 수정하거나 삭제할 수 있습니다."),

    // Comment
    INVALID_COMMENT_POLICY(HttpStatus.BAD_REQUEST, "CME01", "유효하지 않은 댓글 정보입니다."),

    // Trade Image
    TRADE_IMAGE_NOT_FOUND(HttpStatus.NOT_FOUND, "TIE01", "존재하지 않는 교환 게시글 사진입니다."),
    INVALID_TRADE_IMAGE_POLICY(HttpStatus.BAD_REQUEST, "TIE02", "유효하지 않은 교환 게시글 사진입니다."),

    //kakao
    KAKAO_TOKEN_REQUEST_FAILED(HttpStatus.UNAUTHORIZED, "KE01", "카카오 인증에 실패했습니다. 다시 로그인해주세요."),
    KAKAO_API_CALL_FAILED(HttpStatus.BAD_REQUEST, "KE02", "카카오 서버와 통신 중 오류가 발생했습니다."),
    KAKAO_SERVER_ERROR(HttpStatus.BAD_GATEWAY, "KE03", "카카오 서버와 통신에 실패햇습니다."),

    //naver
    NAVER_TOKEN_REQUEST_FAILED(HttpStatus.UNAUTHORIZED, "NE01", "네이버 인증에 실패했습니다. 다시 로그인해주세요."),
    NAVER_API_CALL_FAILED(HttpStatus.BAD_REQUEST, "NE02", "네이버 서버와 통신 중 오류가 발생했습니다."),
    NAVER_SERVER_ERROR(HttpStatus.BAD_GATEWAY, "NE03", "네이버 서버와 통신에 실패했습니다."),
    //apple
    APPLE_TOKEN_REQUEST_FAILED(HttpStatus.UNAUTHORIZED, "APE01", "애플 인증에 실패했습니다. 다시 로그인해주세요."),
    APPLE_API_CALL_FAILED(HttpStatus.BAD_REQUEST, "APE02", "애플 서버와 통신 중 오류가 발생했습니다."),
    APPLE_SERVER_ERROR(HttpStatus.BAD_GATEWAY, "APE03", "애플 서버와 통신에 실패했습니다."),

    //elastic search
    ELASTICSEARCH_INDEX_FAILED(HttpStatus.BAD_GATEWAY, "ES001", "검색 색인 처리에 실패했습니다."),
    SEARCH_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "ES002", "지금은 검색을 사용할 수 없습니다. 잠시 후 다시 시도해 주세요."),

    //news
    NEWS_BATCH_STATE_CONFLICT(HttpStatus.CONFLICT, "NWE001", "신상 소식 회차 상태가 맞지 않아 처리할 수 없습니다."),
    NEWS_TOPIC_NOT_FOUND(HttpStatus.NOT_FOUND, "NWE002", "존재하지 않는 신상 소식 주제입니다.")
    ;

    private final HttpStatus status;
    private final String code;
    private final String message;
}
