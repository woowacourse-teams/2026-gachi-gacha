package com.gachi.gacha.server.gacha.presentation;

import com.gachi.gacha.server.common.auth.resolver.Auth;
import com.gachi.gacha.server.common.config.SwaggerConfig;
import com.gachi.gacha.server.common.domain.dto.BaseResponse;
import com.gachi.gacha.server.favorite.gacha.application.GachaFavoriteService;
import com.gachi.gacha.server.gacha.application.GachaSearchService;
import com.gachi.gacha.server.gacha.application.GachaService;
import com.gachi.gacha.server.gacha.application.dto.GachaDocument;
import com.gachi.gacha.server.gacha.application.dto.GachaInfo;
import com.gachi.gacha.server.gacha.application.dto.GachaSearchCondition;
import com.gachi.gacha.server.gacha.application.dto.GachaWithStoreCountInfo;
import com.gachi.gacha.server.gacha.presentation.dto.GachaDetailResponse;
import com.gachi.gacha.server.gacha.presentation.dto.GachaResponse;
import com.gachi.gacha.server.gacha.presentation.dto.GachaWithStoreCountResponse;
import com.gachi.gacha.server.common.infra.elastic.dto.SearchResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.data.web.PageableDefault;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "가챠", description = "가챠 상품 조회")
@RestController
@RequestMapping("/gachas")
@RequiredArgsConstructor
public class GachaController {

    private final GachaService gachaService;
    private final GachaSearchService gachaSearchService;
    private final GachaFavoriteService gachaFavoriteService;

    @Operation(summary = "가챠 목록 조회")
    @GetMapping(params = {"!categoryIds"})
    public BaseResponse<Page<GachaResponse>> readGacha(
            @Parameter(description = "가챠 이름 검색어. 생략하면 전체를 조회한다.", example = "쿠로미")
            @RequestParam(required = false) final String keyword,
            @ParameterObject
            @PageableDefault(sort = "createdAt", direction = Direction.DESC) final Pageable pageable
    ) {
        Page<GachaInfo> gachas = gachaService.findAllGacha(keyword, pageable);
        return BaseResponse.ok(gachas.map(GachaResponse::from));
    }

    @Operation(summary = "가챠 목록 조회")
    @GetMapping(params = {"categoryIds"})
    public BaseResponse<Page<GachaWithStoreCountResponse>> readGachaWithStoreCount(
            @Parameter(
                    description = "카테고리 ID 목록. 쉼표로 구분한다. 이 값을 보내면 카테고리 조회로 동작한다.",
                    example = "1,3",
                    required = false
            )
            @RequestParam final List<Long> categoryIds,
            @ParameterObject
            final Pageable pageable
    ) {
        Page<GachaWithStoreCountInfo> gachas = gachaService.findAllGachaByIds(categoryIds, pageable);
        return BaseResponse.ok(gachas.map(GachaWithStoreCountResponse::from));
    }

    @Operation(
            summary = "가챠 상세 조회 (로그인은 선택)",
            description = "로그인하면 내가 찜한 가챠에 favorite=true 가 표시된다."
    )
    @SecurityRequirement(name = SwaggerConfig.BEARER_AUTH)
    @GetMapping("/{gachaId}")
    public BaseResponse<GachaDetailResponse> readGacha(
            @Auth(required = false) final Long memberId,
            @Parameter(description = "가챠 ID", example = "1") @PathVariable final Long gachaId
    ) {
        GachaInfo gachaInfo = gachaService.findGachaById(gachaId);
        boolean favorite = gachaFavoriteService.isFavorite(memberId, gachaId);
        return BaseResponse.ok(GachaDetailResponse.of(gachaInfo, favorite));
    }

    @Operation(summary = "가챠 검색")
    @GetMapping("/search")
    public SearchResult<GachaDocument> search(
            @Parameter(description = "검색어") @RequestParam(required = false) final String keyword,
            @Parameter(description = "카테고리 아이디") @RequestParam(required = false) final List<Long> categoryIds,
            @Parameter(description = "위도") @RequestParam(required = false) final Double latitude,
            @Parameter(description = "경도") @RequestParam(required = false) final Double longitude,
            @Parameter(description = "검색 반경") @RequestParam(required = false) final Double distanceKm,
            @Parameter(description = "0부터 시작하는 페이지 번호. 검색 결과는 최대 10,000건까지 조회할 수 있다.")
            @RequestParam(defaultValue = "0") final int page,
            @Parameter(description = "페이지 크기. 1 이상이며, 50을 초과하면 50을 적용한다.")
            @RequestParam(defaultValue = "20") final int size) throws IOException {
        return gachaSearchService.search(new GachaSearchCondition(keyword, categoryIds, latitude, longitude, distanceKm, page, Math.min(size, 50)));
    }
}
