package com.reservation.notice;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

// 열려 있는 화면에 알림함의 변화를 바로 알린다 (SSE).
// 알림 자체는 DB에 있다. 여기 있는 연결은 끊겨도 잃는 것이 없다: 브라우저가 아무 서버에나 다시 연결하면 지금 상태를 새로 받는다.
// 손님이 다른 서버에 연결돼 있을 수 있어, 바뀐 사실을 Redis로 모든 서버에 알리고 연결을 가진 서버가 보낸다
@Slf4j
@Component
@RequiredArgsConstructor
public class NoticeStream implements MessageListener {

    public static final String CHANNEL = "notices";
    // 끊기면 브라우저가 스스로 다시 연결한다. 그때 로그인을 다시 확인하므로, 로그아웃한 뒤에도 계속 받는 시간이 이만큼으로 제한된다
    private static final Duration TIMEOUT = Duration.ofMinutes(5);

    private final NoticeService noticeService;
    private final StringRedisTemplate redis;

    // 연결 → 회원 번호. shortcut: 알림마다 모든 연결을 훑는다. 연결이 수만 개가 되면 회원별로 묶는다
    private final Map<SseEmitter, Long> connections = new ConcurrentHashMap<>();

    SseEmitter connect(Long memberId) {
        SseEmitter emitter = new SseEmitter(TIMEOUT.toMillis());
        emitter.onCompletion(() -> connections.remove(emitter));
        emitter.onTimeout(emitter::complete);
        // 등록을 먼저 한다. 상태를 먼저 읽으면 그 사이에 생긴 알림을 놓친다
        connections.put(emitter, memberId);
        try {
            send(emitter, memberId);
        } catch (RuntimeException e) {
            connections.remove(emitter); // 응답으로 나가지 못한 연결은 끝나는 신호가 없어 직접 치운다
            throw e;
        }
        return emitter;
    }

    // 커밋한 뒤에 알린다. 먼저 알리면 다른 서버가 아직 보이지 않는 알림을 찾으러 간다
    @TransactionalEventListener(fallbackExecution = true)
    public void publish(NoticesChanged event) {
        try {
            redis.convertAndSend(CHANNEL, event.memberId().toString());
        } catch (RuntimeException e) {
            // 예약이나 환불은 이미 끝났다. 알림은 DB에 있어 다음 화면에서 보이므로 여기서 멈춘다
            log.error("새 알림 신호 보내기 실패: 회원 {}", event.memberId(), e);
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        Long memberId = Long.valueOf(new String(message.getBody()));
        connections.forEach((emitter, owner) -> {
            if (owner.equals(memberId)) send(emitter, memberId);
        });
    }

    // 끊긴 연결은 보내 봐야 알 수 있다. 중간의 프록시가 조용한 연결을 끊는 것도 막는다
    @Scheduled(cron = "${schedule.notice-heartbeat}")
    public void heartbeat() {
        connections.keySet().forEach(emitter -> send(emitter, SseEmitter.event().comment("")));
    }

    // 열린 연결이 있으면 서버가 끝나기를 기다리느라 30초 동안 꺼지지 않는다
    @EventListener(ContextClosedEvent.class)
    public void closeAll() {
        connections.keySet().forEach(SseEmitter::complete);
    }

    int connectionCount() {
        return connections.size();
    }

    // 읽기와 보내기를 묶는다. 두 알림이 겹쳐 왔을 때 먼저 읽은 옛 숫자가 나중에 도착하지 않게 한다
    private void send(SseEmitter emitter, Long memberId) {
        synchronized (emitter) {
            send(emitter, SseEmitter.event().name("unread").data(noticeService.unread(memberId)));
        }
    }

    private void send(SseEmitter emitter, SseEmitter.SseEventBuilder event) {
        try {
            emitter.send(event);
        } catch (IOException | IllegalStateException e) {
            // 손님이 화면을 닫았다. 연결 정리는 서블릿 컨테이너가 이어서 한다
            log.debug("알림 연결이 끊김: {}", e.getMessage());
            connections.remove(emitter);
        }
    }
}
