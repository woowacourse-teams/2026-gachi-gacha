package com.gachi.gacha.server.favorite.presentation;

import static org.assertj.core.api.Assertions.assertThat;

import com.gachi.gacha.server.common.auth.jwt.JwtProperty;
import com.gachi.gacha.server.common.auth.jwt.JwtProvider;
import com.gachi.gacha.server.common.exception.ErrorCode;
import com.gachi.gacha.server.favorite.gacha.domain.GachaFavorite;
import com.gachi.gacha.server.favorite.gacha.domain.GachaFavoriteJpaRepository;
import com.gachi.gacha.server.favorite.store.domain.StoreFavorite;
import com.gachi.gacha.server.favorite.store.domain.StoreFavoriteJpaRepository;
import com.gachi.gacha.server.favorite.trade.domain.TradeFavorite;
import com.gachi.gacha.server.favorite.trade.domain.TradeFavoriteJpaRepository;
import com.gachi.gacha.server.gacha.domain.Gacha;
import com.gachi.gacha.server.gacha.domain.GachaJpaRepository;
import com.gachi.gacha.server.member.domain.Member;
import com.gachi.gacha.server.member.domain.MemberJpaRepository;
import com.gachi.gacha.server.member.domain.auth.vo.OauthId;
import com.gachi.gacha.server.member.domain.auth.vo.OauthProviderType;
import com.gachi.gacha.server.store.domain.Store;
import com.gachi.gacha.server.store.domain.StoreDetail;
import com.gachi.gacha.server.store.domain.StoreDetailJpaRepository;
import com.gachi.gacha.server.store.domain.StoreJpaRepository;
import com.gachi.gacha.server.trade.domain.Trade;
import com.gachi.gacha.server.trade.domain.TradeJpaRepository;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.ExtractableResponse;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 교환글·매장·가챠 상세 응답의 favorite 값을 실제 HTTP 요청으로 검증한다.
 *
 * <p>요청은 테스트와 다른 스레드에서 처리되므로 테스트 자체에는 트랜잭션을 걸지 않고, 데이터는 직접 만들고 지운다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DetailFavoriteControllerTest {

    private static final String API = "/api/v1";

    private enum Target {
        TRADE, STORE, GACHA
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JwtProvider jwtProvider;

    @Autowired
    private JwtProperty jwtProperty;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private MemberJpaRepository memberJpaRepository;

    @Autowired
    private TradeJpaRepository tradeJpaRepository;

    @Autowired
    private StoreJpaRepository storeJpaRepository;

    @Autowired
    private StoreDetailJpaRepository storeDetailJpaRepository;

    @Autowired
    private GachaJpaRepository gachaJpaRepository;

    @Autowired
    private TradeFavoriteJpaRepository tradeFavoriteJpaRepository;

    @Autowired
    private StoreFavoriteJpaRepository storeFavoriteJpaRepository;

    @Autowired
    private GachaFavoriteJpaRepository gachaFavoriteJpaRepository;

    private Long ownerId;
    private Long viewerId;
    private Long tradeId;
    private Long storeId;
    private Long gachaId;

    @BeforeEach
    void setUp() {
        RestAssured.port = port;

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            Member owner = memberJpaRepository.save(createMember("owner"));
            ownerId = owner.getId();
            viewerId = memberJpaRepository.save(createMember("viewer")).getId();

            tradeId = tradeJpaRepository.save(Trade.builder().member(owner).title("교환글").build()).getId();

            Store store = storeJpaRepository.save(Store.builder()
                    .name("매장")
                    .latitude(37.5663)
                    .longitude(126.9779)
                    .address("서울특별시 중구 세종대로 110")
                    .build());
            storeDetailJpaRepository.save(StoreDetail.builder().store(store).facilities(List.of()).build());
            storeId = store.getId();

            gachaId = gachaJpaRepository.save(Gacha.builder().name("가챠").build()).getId();
        });
    }

    @AfterEach
    void tearDown() {
        // 찜 데이터는 DB의 ON DELETE CASCADE 로 대상과 함께 지워진다.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            tradeJpaRepository.deleteAllByIdInBatch(List.of(tradeId));
            storeDetailJpaRepository.deleteAllByIdInBatch(List.of(storeId));
            storeJpaRepository.deleteAllByIdInBatch(List.of(storeId));
            gachaJpaRepository.deleteAllByIdInBatch(List.of(gachaId));
            memberJpaRepository.deleteAllByIdInBatch(List.of(ownerId, viewerId));
        });
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    @DisplayName("내가 찜한 대상의 상세를 조회하면 favorite은 true다")
    void returnsTrueWhenViewerFavorited(final Target target) {
        addFavorite(target, viewerId);

        assertFavorite(readDetail(target, viewerId), true);
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    @DisplayName("다른 회원만 찜한 대상의 상세를 조회하면 favorite은 false다")
    void returnsFalseWhenOnlyOtherMemberFavorited(final Target target) {
        addFavorite(target, ownerId);

        assertFavorite(readDetail(target, viewerId), false);
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    @DisplayName("비로그인으로 상세를 조회하면 favorite은 false다")
    void returnsFalseWhenAnonymous(final Target target) {
        addFavorite(target, viewerId);

        assertFavorite(readDetail(target, null), false);
    }

    /**
     * 만료된 토큰을 비로그인으로 처리하면 로그인한 회원에게 찜하지 않은 것으로 보인다.
     * 클라이언트가 토큰을 갱신하고 다시 요청할 수 있도록 401을 반환해야 한다.
     */
    @ParameterizedTest
    @EnumSource(Target.class)
    @DisplayName("만료된 토큰으로 상세를 조회하면 401을 반환하고, 새 토큰으로 다시 요청하면 찜 여부를 반환한다")
    void returnsUnauthorizedWhenAccessTokenExpired(final Target target) {
        addFavorite(target, viewerId);

        ExtractableResponse<Response> response = readDetailWithToken(target, createExpiredToken(viewerId));

        assertThat(response.statusCode())
                .as("응답 본문: %s", response.asString())
                .isEqualTo(HttpStatus.UNAUTHORIZED.value());
        assertThat(response.jsonPath().getString("code")).isEqualTo(ErrorCode.UNAUTHORIZATION_TOKEN.getCode());
        assertFavorite(readDetail(target, viewerId), true);
    }

    @Test
    @DisplayName("교환글 상태를 변경해도 응답의 favorite은 실제 찜 여부와 같다")
    void keepsFavoriteInTradeStatusUpdateResponse() {
        addFavorite(Target.TRADE, ownerId);

        ExtractableResponse<Response> response = request(ownerId)
                .contentType(ContentType.JSON)
                .body("{\"status\": \"COMPLETED\"}")
                .patch(API + "/trades/" + tradeId + "/status")
                .then().extract();

        assertFavorite(response, true);
    }

    private void addFavorite(final Target target, final Long memberId) {
        Member member = memberJpaRepository.getReferenceById(memberId);
        switch (target) {
            case TRADE -> tradeFavoriteJpaRepository.save(
                    TradeFavorite.of(member, tradeJpaRepository.getReferenceById(tradeId)));
            case STORE -> storeFavoriteJpaRepository.save(
                    StoreFavorite.of(member, storeJpaRepository.getReferenceById(storeId)));
            case GACHA -> gachaFavoriteJpaRepository.save(
                    GachaFavorite.of(member, gachaJpaRepository.getReferenceById(gachaId)));
        }
    }

    private ExtractableResponse<Response> readDetail(final Target target, final Long memberId) {
        return request(memberId).get(detailPath(target)).then().extract();
    }

    private ExtractableResponse<Response> readDetailWithToken(final Target target, final String accessToken) {
        return requestWithToken(accessToken).get(detailPath(target)).then().extract();
    }

    private String detailPath(final Target target) {
        return API + switch (target) {
            case TRADE -> "/trades/" + tradeId;
            case STORE -> "/stores/" + storeId;
            case GACHA -> "/gachas/" + gachaId;
        };
    }

    private RequestSpecification request(final Long memberId) {
        if (memberId == null) {
            return RestAssured.given();
        }
        return requestWithToken(jwtProvider.createToken(memberId));
    }

    private RequestSpecification requestWithToken(final String accessToken) {
        return RestAssured.given().header("Authorization", "Bearer " + accessToken);
    }

    private String createExpiredToken(final Long memberId) {
        JwtProperty expiredProperty = new JwtProperty(
                jwtProperty.secretKey(), -1L, jwtProperty.refreshTokenExpirationDay());
        return new JwtProvider(expiredProperty).createToken(memberId);
    }

    private void assertFavorite(final ExtractableResponse<Response> response, final boolean expected) {
        assertThat(response.statusCode())
                .as("응답 본문: %s", response.asString())
                .isEqualTo(HttpStatus.OK.value());
        assertThat(response.jsonPath().<Boolean>get("data.favorite")).isEqualTo(expected);
    }

    private Member createMember(final String nickname) {
        return Member.builder()
                .oauthId(new OauthId(nickname + UUID.randomUUID(), OauthProviderType.KAKAO))
                .oauthUsername(nickname + "-oauth")
                .nickname(nickname)
                .build();
    }
}
