package com.reservation.store;

import java.net.URI;
import java.time.LocalDate;

import com.reservation.global.security.LoginMember;
import com.reservation.global.web.PageResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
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

    @GetMapping("/{storeId}")
    public StoreResponse get(@PathVariable Long storeId) {
        return storeService.get(storeId);
    }
}
