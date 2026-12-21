package com.reservation.queue;

import java.net.URI;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.global.security.LoginMember;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class QueueController {

    private final QueueService queueService;

    // 손님만 (SecurityConfig). 이미 줄을 섰으면 같은 순번표를 돌려준다
    @PostMapping("/api/v1/stores/{storeId}/queue-tickets")
    public ResponseEntity<QueueTicketResponse> join(@AuthenticationPrincipal LoginMember loginMember,
                                                    @PathVariable Long storeId) {
        QueueTicketResponse ticket = queueService.join(loginMember.getId(), storeId);
        return ResponseEntity.created(URI.create("/api/v1/queue-tickets/" + ticket.id())).body(ticket);
    }

    // 순번표 ID는 "가게-회원". 한 회원은 가게마다 한 번만 줄을 서므로 이 둘이면 충분하고, 주인도 ID로 바로 확인된다
    @GetMapping("/api/v1/queue-tickets/{storeId:\\d+}-{memberId:\\d+}")
    public QueueTicketResponse get(@AuthenticationPrincipal LoginMember loginMember,
                                   @PathVariable Long storeId, @PathVariable Long memberId) {
        if (!loginMember.getId().equals(memberId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "순번표 " + storeId + "-" + memberId);
        }
        return queueService.get(memberId, storeId);
    }
}
