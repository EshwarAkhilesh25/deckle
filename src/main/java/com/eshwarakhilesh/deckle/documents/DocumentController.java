package com.eshwarakhilesh.deckle.documents;

import com.eshwarakhilesh.deckle.accounts.SignedIn;
import com.eshwarakhilesh.deckle.documents.DocumentService.Sharing;
import com.eshwarakhilesh.deckle.documents.DocumentService.Summary;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/documents")
class DocumentController {
  record Title(
      @NotBlank(message = "Give it a name") @Size(max = 200, message = "This is too long")
          String title) {}

  record Invitation(
      @NotBlank(message = "Enter an email") String email, @NotNull(message = "Choose") Role role) {
    @AssertTrue(message = "There can be only one owner")
    boolean isRole() {
      return role != Role.OWNER;
    }
  }

  record LinkChange(Role role) {
    @AssertTrue(message = "A link can't make somebody the owner")
    boolean isRole() {
      return role != Role.OWNER;
    }
  }

  record Visit(@NotBlank String key) {}

  private final DocumentService documents;

  DocumentController(DocumentService documents) {
    this.documents = documents;
  }

  @GetMapping
  List<Summary> list(
      @AuthenticationPrincipal SignedIn user, @RequestParam(required = false) String search) {
    return documents.list(user, search);
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  Map<String, UUID> create(
      @AuthenticationPrincipal SignedIn user, @Valid @RequestBody Title body) {
    return Map.of("id", documents.create(user, body.title()));
  }

  @PutMapping("/{id}/title")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void rename(
      @AuthenticationPrincipal SignedIn user,
      @PathVariable UUID id,
      @Valid @RequestBody Title body) {
    documents.rename(id, user, body.title());
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void delete(@AuthenticationPrincipal SignedIn user, @PathVariable UUID id) {
    documents.delete(id, user);
  }

  @PostMapping("/{id}/restoration")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void restore(@AuthenticationPrincipal SignedIn user, @PathVariable UUID id) {
    documents.restore(id, user);
  }

  @GetMapping("/{id}/sharing")
  Sharing sharing(@AuthenticationPrincipal SignedIn user, @PathVariable UUID id) {
    return documents.sharing(id, user);
  }

  @PostMapping("/{id}/people")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void invite(
      @AuthenticationPrincipal SignedIn user,
      @PathVariable UUID id,
      @Valid @RequestBody Invitation body) {
    documents.invite(id, user, body.email(), body.role());
  }

  @DeleteMapping("/{id}/people/{account}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void remove(
      @AuthenticationPrincipal SignedIn user,
      @PathVariable UUID id,
      @PathVariable UUID account) {
    documents.remove(id, user, account);
  }

  @PutMapping("/{id}/link")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void changeLink(
      @AuthenticationPrincipal SignedIn user,
      @PathVariable UUID id,
      @Valid @RequestBody LinkChange body) {
    documents.changeLink(id, user, body.role());
  }

  @PostMapping("/{id}/visits")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void visit(
      @AuthenticationPrincipal SignedIn user,
      @PathVariable UUID id,
      @Valid @RequestBody Visit body) {
    documents.join(id, user, body.key());
  }
}
