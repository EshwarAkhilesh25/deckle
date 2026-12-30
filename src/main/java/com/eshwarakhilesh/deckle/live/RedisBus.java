package com.eshwarakhilesh.deckle.live;

import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/** Moving cursors cause far more messages than edits. Redis keeps them away from the database. */
@Configuration
@ConditionalOnProperty(name = "deckle.bus", havingValue = "redis")
class RedisBus {
  private static final ChannelTopic TOPIC = new ChannelTopic("deckle");

  @Bean
  Bus bus(StringRedisTemplate redis, RedisMessageListenerContainer container) {
    return new Bus() {
      @Override
      public void publish(Signal signal) {
        try {
          redis.convertAndSend(TOPIC.getTopic(), signal.write());
        } catch (RuntimeException e) {
          org.slf4j.LoggerFactory.getLogger(RedisBus.class)
              .warn("Redis can't be reached: {}", e.getMessage());
        }
      }

      @Override
      public void subscribe(Consumer<Signal> receiver) {
        container.addMessageListener(
            (message, pattern) ->
                receiver.accept(
                    Signal.read(new String(message.getBody(), StandardCharsets.UTF_8))),
            TOPIC);
      }
    };
  }
}
