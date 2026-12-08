package com.gachi.gacha.server.notification.application;

import com.gachi.gacha.server.notification.domain.PushToken;
import com.gachi.gacha.server.notification.domain.PushTokenJpaRepository;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 외부 호출인 FCM 발송이 DB 커넥션을 붙잡지 않도록 트랜잭션 없이 실행한다.
 * 무효 토큰 삭제는 발송이 끝난 뒤 {@link PushTokenService}의 짧은 트랜잭션에서 처리한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PushService {

    private final PushTokenJpaRepository pushTokenJpaRepository;
    private final PushTokenService pushTokenService;
    private final PushSender pushSender;

    public Map<Long, List<String>> loadTokensByMember(Collection<Long> memberIds) {
        if (memberIds.isEmpty()) {
            return Map.of();
        }

        return pushTokenJpaRepository.findAllByMemberIdIn(memberIds).stream()
                .collect(Collectors.groupingBy(
                        PushToken::getMemberId,
                        Collectors.mapping(PushToken::getToken, Collectors.toList())));
    }

    public void sendTo(final Long memberId, final PushMessage message) {
        List<String> tokens = pushTokenJpaRepository.findAllByMemberId(memberId)
                .stream()
                .map(PushToken::getToken)
                .toList();
        sendToTokens(memberId, message, tokens);
    }

    public void sendToTokens(Long memberId, PushMessage message, List<String> tokens) {
        if (tokens.isEmpty()) {
            log.debug("푸시 생략: 등록된 토큰 없음. memberId = {}", memberId);
            return;
        }

        List<String> invalidTokens = pushSender.send(tokens, message);
        if (!invalidTokens.isEmpty()) {
            pushTokenService.deleteInvalidTokens(invalidTokens);
            log.info("무효 푸시 토큰 삭제. memberId = {}, deletedCount = {}", memberId, invalidTokens.size());
        }
    }
}
