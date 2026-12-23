package com.reservation.global.config;

import com.reservation.notice.NoticeStream;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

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
}
