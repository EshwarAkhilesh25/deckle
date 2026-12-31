package com.eshwarakhilesh.deckle.accounts;

import com.eshwarakhilesh.deckle.DeckleProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AccountController {
  record Registration(
      @NotBlank(message = "Enter your email")
          @Email(message = "Enter a full email address")
          @Size(max = 254, message = "This is too long")
          String email,
      @NotBlank(message = "Enter your name") @Size(max = 60, message = "This is too long")
          String name,
      @NotBlank(message = "Choose a password")
          @Size(min = 8, message = "Use at least 8 characters")
          @Size(max = 72, message = "Use at most 72 characters")
          String password) {}

  record Credentials(
      @NotBlank(message = "Enter your email") String email,
      @NotBlank(message = "Enter your password") String password) {}

  record Me(UUID id, String email, String name) {
    static Me of(SignedIn user) {
      return new Me(user.id(), user.email(), user.name());
    }
  }

  private final AccountService accounts;
  private final SecurityContextRepository contexts;
  private final Tickets tickets;
  private final DeckleProperties settings;

  AccountController(
      AccountService accounts,
      SecurityContextRepository contexts,
      Tickets tickets,
      DeckleProperties settings) {
    this.accounts = accounts;
    this.contexts = contexts;
    this.tickets = tickets;
    this.settings = settings;
  }

  @PostMapping("/api/accounts")
  @ResponseStatus(HttpStatus.CREATED)
  Me register(
      @Valid @RequestBody Registration body,
      HttpServletRequest request,
      HttpServletResponse response) {
    return enter(accounts.register(body.email(), body.name(), body.password()), request, response);
  }

  @PostMapping("/api/session")
  Me signIn(
      @Valid @RequestBody Credentials body,
      HttpServletRequest request,
      HttpServletResponse response) {
    SignedIn user =
        accounts
            .signIn(body.email(), body.password())
            .orElseThrow(() -> new BadCredentialsException("Wrong email or password"));
    return enter(user, request, response);
  }

  @GetMapping("/api/session")
  Me me(@AuthenticationPrincipal SignedIn user) {
    return Me.of(user);
  }

  /** For the live connection, if it goes to another address than this page. See Tickets. */
  @GetMapping("/api/session/ticket")
  Map<String, String> ticket(@AuthenticationPrincipal SignedIn user) {
    return Map.of("ticket", tickets.issue(user));
  }

  /** The accounts that anybody may use. There are none unless this is a public demo. */
  @GetMapping("/api/guests")
  List<Guest> guests() {
    return settings.demoAccounts() ? Guest.ALL : List.of();
  }

  private Me enter(
      SignedIn user, HttpServletRequest request, HttpServletResponse response) {
    // A new session id at sign-in, so an id planted earlier in the browser is worthless.
    if (request.getSession(false) != null) {
      request.changeSessionId();
    }
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(
        UsernamePasswordAuthenticationToken.authenticated(user, null, List.of()));
    SecurityContextHolder.setContext(context);
    contexts.saveContext(context, request, response);
    return Me.of(user);
  }
}
