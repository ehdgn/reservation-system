package com.reservation.payment;

import com.reservation.global.security.LoginMember;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// 운영자만 (SecurityConfig)
@RestController
@RequestMapping("/api/v1/admin/refunds/{paymentId}")
@RequiredArgsConstructor
public class RefundDeskController {

    private final RefundDeskService refundDeskService;

    @PostMapping("/retry")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void retry(@AuthenticationPrincipal LoginMember loginMember, @PathVariable Long paymentId) {
        refundDeskService.retry(loginMember.getId(), paymentId);
    }

    @PostMapping("/manual-completion")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void completeManually(@AuthenticationPrincipal LoginMember loginMember, @PathVariable Long paymentId,
                                 @Valid @RequestBody CompleteRefundRequest request) {
        refundDeskService.completeManually(loginMember.getId(), paymentId, request.note());
    }
}
