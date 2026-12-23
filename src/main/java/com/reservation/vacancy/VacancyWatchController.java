package com.reservation.vacancy;

import com.reservation.global.security.LoginMember;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// 손님만 (SecurityConfig). 항상 로그인한 본인의 신청만 다룬다.
// 시간대마다 신청은 하나라 여러 번 보내도 결과가 같다. 그래서 POST가 아니라 PUT (휴무일과 같은 방식)
@RestController
@RequestMapping("/api/v1/slots/{slotId}/vacancy-watch")
@RequiredArgsConstructor
public class VacancyWatchController {

    private final VacancyWatchService vacancyWatchService;

    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void watch(@AuthenticationPrincipal LoginMember loginMember, @PathVariable Long slotId,
                      @Valid @RequestBody WatchVacancyRequest request) {
        vacancyWatchService.watch(loginMember.getId(), slotId, request.partySize());
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unwatch(@AuthenticationPrincipal LoginMember loginMember, @PathVariable Long slotId) {
        vacancyWatchService.unwatch(loginMember.getId(), slotId);
    }
}
