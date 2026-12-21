package com.reservation.slot;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import com.reservation.global.security.LoginMember;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/stores/{storeId}/slots")
@RequiredArgsConstructor
public class SlotController {

    private final SlotService slotService;

    // 슬롯 여러 개를 한 번에 만들어 개별 Location 대신 만든 개수를 돌려준다
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Integer> create(@AuthenticationPrincipal LoginMember loginMember,
                                       @PathVariable Long storeId,
                                       @Valid @RequestBody CreateSlotsRequest request) {
        return Map.of("created", slotService.createSlots(loginMember.getId(), storeId, request));
    }

    // 사장님만 (SecurityConfig), 그중에서도 해당 가게 사장님만 (서비스)
    @PatchMapping("/{slotId}")
    public SlotResponse changeCapacity(@AuthenticationPrincipal LoginMember loginMember,
                                       @PathVariable Long storeId,
                                       @PathVariable Long slotId,
                                       @Valid @RequestBody ChangeCapacityRequest request) {
        return slotService.changeCapacity(loginMember.getId(), storeId, slotId, request.capacity());
    }

    @GetMapping
    public List<SlotResponse> listByDate(@PathVariable Long storeId,
                                         @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return slotService.listByDate(storeId, date);
    }
}
