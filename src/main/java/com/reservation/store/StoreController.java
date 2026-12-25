package com.reservation.store;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.time.LocalDate;

import com.reservation.global.security.LoginMember;
import com.reservation.global.web.PageResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/stores")
@RequiredArgsConstructor
public class StoreController {

    private final StoreService storeService;

    // 사장님만 (SecurityConfig). 생성된 가게 주소를 Location 헤더로 알려준다
    @PostMapping
    public ResponseEntity<StoreResponse> create(@AuthenticationPrincipal LoginMember loginMember,
                                                @Valid @RequestBody CreateStoreRequest request) {
        StoreResponse response = storeService.create(loginMember.getId(), request);
        return ResponseEntity.created(URI.create("/api/v1/stores/" + response.id())).body(response);
    }

    @GetMapping
    public PageResponse<StoreResponse> list(@RequestParam(defaultValue = "") String q, @PageableDefault(size = 20) Pageable pageable) {
        return PageResponse.from(storeService.list(q, PageResponse.newestFirst(pageable.getPageNumber(), pageable.getPageSize())));
    }

    // 사장님만 (SecurityConfig), 그중에서도 해당 가게 사장님만 (서비스)
    @PatchMapping("/{storeId}")
    public StoreResponse update(@AuthenticationPrincipal LoginMember loginMember, @PathVariable Long storeId,
                                @Valid @RequestBody UpdateStoreRequest request) {
        return storeService.update(loginMember.getId(), storeId, request);
    }

    // 날짜 하나를 쉬는 날로 둔다. 여러 번 보내도 결과가 같아 POST가 아니라 PUT
    @PutMapping("/{storeId}/holidays/{date}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void addHoliday(@AuthenticationPrincipal LoginMember loginMember, @PathVariable Long storeId, @PathVariable LocalDate date) {
        storeService.addHoliday(loginMember.getId(), storeId, date);
    }

    @DeleteMapping("/{storeId}/holidays/{date}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeHoliday(@AuthenticationPrincipal LoginMember loginMember, @PathVariable Long storeId, @PathVariable LocalDate date) {
        storeService.removeHoliday(loginMember.getId(), storeId, date);
    }

    // 가게마다 하나라 올리면 바뀐다. 여러 번 보내도 결과가 같아 PUT. 그림 파일을 그대로 본문에 담아 보낸다
    @PutMapping(path = "/{storeId}/logo", consumes = MediaType.IMAGE_JPEG_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeLogo(@AuthenticationPrincipal LoginMember loginMember, @PathVariable Long storeId, InputStream body) throws IOException {
        // 아주 큰 파일을 보내도 한도보다 한 바이트 많은 데서 읽기를 멈춘다. 그 한 바이트로 서비스가 너무 크다는 것을 안다
        storeService.changeLogo(loginMember.getId(), storeId, body.readNBytes(StoreService.MAX_LOGO_BYTES + 1));
    }

    @DeleteMapping("/{storeId}/logo")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeLogo(@AuthenticationPrincipal LoginMember loginMember, @PathVariable Long storeId) {
        storeService.removeLogo(loginMember.getId(), storeId);
    }

    // v는 로고 번호(StoreResponse.logoUrl). 같은 번호의 로고는 절대 바뀌지 않으므로, 한 번 받은 브라우저는 다시 묻지 않는다
    @GetMapping("/{storeId}/logo")
    public ResponseEntity<byte[]> logo(@PathVariable Long storeId, @RequestParam Long v) {
        byte[] content = storeService.logo(storeId, v);
        // private: 응답마다 그 사람의 CSRF 쿠키가 붙어서, 중간 서버(프록시)가 저장해 다른 사람에게 주면 안 된다
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG)
                .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePrivate().immutable()).body(content);
    }

    @GetMapping("/{storeId}")
    public StoreResponse get(@PathVariable Long storeId) {
        return storeService.get(storeId);
    }
}
