package com.reservation.global.config;

import com.reservation.notice.NoticeStream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.config.SessionRepositoryCustomizer;
import org.springframework.session.data.redis.RedisIndexedSessionRepository;
import org.springframework.session.data.redis.RedisSessionMapper;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

@Slf4j
@Configuration
public class RedisConfig {

    // 다른 서버에서 생긴 알림도 듣는다 (NoticeStream)
    @Bean
    public RedisMessageListenerContainer noticeListener(RedisConnectionFactory connectionFactory, NoticeStream noticeStream) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(noticeStream, ChannelTopic.of(NoticeStream.CHANNEL));
        return container;
    }

    // 세션을 지우는 순간 그 세션으로 처리 중이던 요청이 있으면, 끝나면서 마지막 접속 시각만 다시 적어 반쪽짜리 세션이 남는다.
    // 기본 동작은 그 쿠키를 든 모든 요청이 500이 되는 것이라, 없는 세션(로그아웃 상태)으로 본다
    @Bean
    public SessionRepositoryCustomizer<RedisIndexedSessionRepository> ignoreBrokenSessions() {
        RedisSessionMapper mapper = new RedisSessionMapper();
        return repository -> repository.setRedisSessionMapper((id, values) -> {
            if (!values.containsKey("creationTime")) {
                log.warn("지운 세션이 일부만 다시 저장되어 무시합니다");
                return null;
            }
            return mapper.apply(id, values);
        });
    }
}
