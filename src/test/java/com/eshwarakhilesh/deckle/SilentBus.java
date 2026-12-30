package com.eshwarakhilesh.deckle;

import com.eshwarakhilesh.deckle.live.Bus;
import java.util.function.Consumer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Loses every message, to prove that no change depends on them. */
@Component
@ConditionalOnProperty(name = "deckle.bus", havingValue = "silent")
class SilentBus implements Bus {
  @Override
  public void publish(Signal signal) {}

  @Override
  public void subscribe(Consumer<Signal> receiver) {}
}
