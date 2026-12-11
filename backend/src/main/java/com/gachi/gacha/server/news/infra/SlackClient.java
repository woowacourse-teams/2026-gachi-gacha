package com.gachi.gacha.server.news.infra;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 슬랙 Web API 클라이언트. 웹훅이 아니라 봇 토큰으로 보내야 같은 메시지를 다시 그리고(chat.update) 스레드에 답할 수 있다.
 *
 * <p>슬랙은 실패해도 HTTP 200 에 {"ok": false, "error": "..."} 를 돌려주므로 ok 값으로 성공을 판단한다.
 * 재시도는 메시지 보내기와 안내만 하고(다시 그리기는 재시도하지 않는다), 슬랙이 메시지를 만들지 않은 게 확실한
 * 429 와 연결 실패만 다시 보낸다. 응답 타임아웃과 5xx 는 슬랙이 이미 메시지를 만들었을 수 있어서 다시 보내면
 * 승인 카드가 두 번 생길 수 있으므로 재시도하지 않는다.
 * ok 가 false 인 응답(채널 없음, 권한 없음 등)은 다시 해도 같아서 재시도하지 않는다.
 * 봇 토큰이 없으면(로컬·테스트) 호출하지 않고 보낼 메시지를 로그로 남긴다. 로그와 예외 메시지에 토큰은 넣지 않는다.
 */
@Slf4j
public class SlackClient {

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final @Nullable String botToken;
    private final RetryTemplate retryTemplate;

    public SlackClient(
            final RestTemplate restTemplate,
            final ObjectMapper objectMapper,
            final String baseUrl,
            @Nullable final String botToken,
            final RetryTemplate retryTemplate
    ) {
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl;
        this.botToken = botToken;
        this.retryTemplate = retryTemplate;
    }

    /**
     * @return 보낸 메시지의 ts (메시지 ID). 봇 토큰이 없으면 null
     */
    public @Nullable String postMessage(final String channel, final SlackMessage message) {
        ObjectNode body = message.toBody(objectMapper).put("channel", channel);
        JsonNode response = call("chat.postMessage", body, true);
        return response == null ? null : response.path("ts").asString(null);
    }

    /**
     * 같은 메시지를 다시 그린다. 상태가 바뀔 때마다 부르는 보조 표시라서 실패해도 다시 시도하지 않는다.
     * 실패하면 {@link SlackException} 을 던지니 호출하는 쪽이 로그만 남기고 넘어간다.
     */
    public void updateMessage(final String channel, final String messageTs, final SlackMessage message) {
        ObjectNode body = message.toBody(objectMapper).put("channel", channel).put("ts", messageTs);
        call("chat.update", body, false);
    }

    /**
     * 승인 요청 메시지의 스레드에 답글을 단다. 발송 결과처럼 자세한 내용을 남길 때 쓴다. 보조 표시라서 실패해도 다시 시도하지 않는다.
     */
    public void postThreadReply(final String channel, final String threadTs, final String text) {
        call("chat.postMessage", objectMapper.createObjectNode()
                .put("channel", channel).put("thread_ts", threadTs).put("text", text), false);
    }

    /**
     * 그 사람에게만 보이는 안내. 승인자가 아닌 사람이 버튼을 눌렀을 때 쓴다.
     */
    public void postEphemeral(final String channel, final String userId, final String text) {
        call("chat.postEphemeral", objectMapper.createObjectNode()
                .put("channel", channel).put("user", userId).put("text", text), true);
    }

    private @Nullable JsonNode call(final String method, final ObjectNode body, final boolean retry) {
        if (botToken == null || botToken.isBlank()) {
            log.info("[슬랙 미발송] 봇 토큰 없음. method = {}, message = {}", method, body);
            return null;
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType(MediaType.APPLICATION_JSON, StandardCharsets.UTF_8));
        headers.setBearerAuth(botToken);
        HttpEntity<String> request = new HttpEntity<>(body.toString(), headers);

        String response = retry ? retryTemplate.invoke(() -> post(method, request)) : post(method, request);
        JsonNode json = objectMapper.readTree(response == null ? "{}" : response);
        if (!json.path("ok").asBoolean(false)) {
            throw new SlackException(method + " 실패: " + json.path("error").asString("unknown"));
        }
        return json;
    }

    /**
     * 한 번 보낸다. 슬랙이 처리하지 않은 게 확실한 실패(429, 연결 실패)만 다시 해 볼 만한 실패로 던지고, 재시도는 호출하는 쪽이 정한다.
     */
    private @Nullable String post(final String method, final HttpEntity<String> request) {
        try {
            return restTemplate.postForObject(baseUrl + "/" + method, request, String.class);
        } catch (HttpStatusCodeException e) {
            int status = e.getStatusCode().value();
            throw new SlackException(method + " 호출 실패: HTTP " + status, status == 429, ExternalCallRetry.retryAfter(e.getResponseHeaders()));
        } catch (ResourceAccessException e) {
            throw new SlackException(method + " 호출 실패: 네트워크/타임아웃", isNotConnected(e), null);
        } catch (RestClientException e) {
            throw new SlackException(method + " 호출 실패: " + e.getClass().getSimpleName());
        }
    }

    /**
     * 연결조차 되지 않아 요청이 슬랙에 닿지 않은 실패. 응답 타임아웃은 슬랙이 이미 처리했을 수 있어서 여기에 넣지 않는다.
     */
    private static boolean isNotConnected(final ResourceAccessException e) {
        Throwable cause = e.getCause();
        return cause instanceof ConnectException || cause instanceof NoRouteToHostException || cause instanceof UnknownHostException;
    }

    /**
     * 슬랙에 보낼 메시지. text 는 알림과 블록을 못 보여주는 곳에 쓰이고, blocks 가 실제 화면이다.
     */
    public record SlackMessage(String text, ArrayNode blocks) {

        ObjectNode toBody(final ObjectMapper objectMapper) {
            ObjectNode body = objectMapper.createObjectNode().put("text", text);
            body.set("blocks", blocks);
            return body;
        }
    }

    public static class SlackException extends RuntimeException implements ExternalCallFailure {

        private final boolean retryable;
        private final @Nullable Duration retryAfter;

        public SlackException(final String message) {
            this(message, false, null);
        }

        public SlackException(final String message, final boolean retryable, @Nullable final Duration retryAfter) {
            super(message);
            this.retryable = retryable;
            this.retryAfter = retryAfter;
        }

        @Override
        public boolean isRetryable() {
            return retryable;
        }

        @Override
        public @Nullable Duration retryAfter() {
            return retryAfter;
        }
    }
}
