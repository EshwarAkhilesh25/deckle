package com.eshwarakhilesh.deckle;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class DeckleApplication {
  public static void main(String[] args) {
    SpringApplication.run(DeckleApplication.class, args);
  }
}
