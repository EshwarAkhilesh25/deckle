package com.eshwarakhilesh.deckle;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** The settings are explained in application.properties. */
@ConfigurationProperties("deckle")
public record DeckleProperties(
    String serverName,
    String bus,
    int maxDocumentSize,
    int snapshotEvery,
    Duration idleTime,
    int maxSignInAttempts,
    Duration signInWindow) {}
