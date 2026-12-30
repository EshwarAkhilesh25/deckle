package com.eshwarakhilesh.deckle.lab;

import com.eshwarakhilesh.deckle.accounts.SignedIn;
import com.eshwarakhilesh.deckle.documents.DocumentService;
import com.eshwarakhilesh.deckle.shared.Problem;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Switches for the demo. They live with the tests, so no released version contains them. */
@RestController
@RequestMapping("/api/lab")
@ConditionalOnProperty("deckle.lab")
class LabController {
  record State(List<Cluster.Status> servers, Robots.Report robots) {}

  record Switch(boolean running) {}

  record Crowd(@NotNull UUID document, @Min(2) @Max(200) int robots) {}

  private final Cluster cluster;
  private final DocumentService documents;

  LabController(Cluster cluster, DocumentService documents) {
    this.cluster = cluster;
    this.documents = documents;
  }

  @GetMapping
  State state() {
    return new State(cluster.status(), cluster.robots == null ? null : cluster.robots.report());
  }

  @PutMapping("/servers/{index}")
  @ResponseStatus(HttpStatus.ACCEPTED)
  void change(@PathVariable int index, @RequestBody Switch body) {
    if (!body.running() && cluster.running() < 2) {
      throw Problem.conflict("One server has to stay");
    }
    // Later, because it may be the very server that is answering this request.
    Thread.ofPlatform().start(
        () -> {
          try {
            Thread.sleep(150);
          } catch (InterruptedException e) {
            return;
          }
          if (body.running()) {
            cluster.start(index);
          } else {
            cluster.crash(index);
          }
        });
  }

  @PostMapping("/robots")
  @ResponseStatus(HttpStatus.ACCEPTED)
  void robots(@AuthenticationPrincipal SignedIn user, @Valid @RequestBody Crowd body) {
    if (!documents.require(body.document(), user).canEdit()) {
      throw Problem.forbidden("You can read this document but not change it");
    }
    synchronized (cluster) {
      if (cluster.robots != null && cluster.robots.report().running()) {
        throw Problem.conflict("The robots are still writing");
      }
      cluster.robots = new Robots(cluster, body.document(), body.robots());
    }
    Thread.ofPlatform().daemon().start(cluster.robots::run);
  }
}
