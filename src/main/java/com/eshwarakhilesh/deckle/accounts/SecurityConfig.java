package com.eshwarakhilesh.deckle.accounts;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthenticatedAuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

@Configuration
class SecurityConfig {

  @Bean
  SecurityFilterChain security(
      HttpSecurity http, SecurityContextRepository contexts, Tickets tickets)
      throws Exception {
    var signedIn = AuthenticatedAuthorizationManager.<RequestAuthorizationContext>authenticated();
    return http
        // The session is a cookie, so every change must also prove it comes from our own pages.
        .csrf(csrf -> csrf.spa())
        .securityContext(context -> context.securityContextRepository(contexts))
        .headers(
            headers ->
                headers
                    .contentSecurityPolicy(
                        policy ->
                            policy.policyDirectives(
                                "default-src 'self'; img-src 'self' data:; object-src 'none';"
                                    + " base-uri 'none'; frame-ancestors 'none';"
                                    + " style-src 'self' 'unsafe-inline'"))
                    // Share links contain a key, which other sites must not see.
                    .referrerPolicy(
                        referrer ->
                            referrer.policy(
                                org.springframework.security.web.header.writers
                                    .ReferrerPolicyHeaderWriter.ReferrerPolicy.SAME_ORIGIN)))
        .exceptionHandling(
            errors ->
                errors.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
        .requestCache(cache -> cache.disable())
        .logout(
            logout ->
                logout
                    .logoutRequestMatcher(
                        PathPatternRequestMatcher.pathPattern(HttpMethod.DELETE, "/api/session"))
                    .logoutSuccessHandler(
                        new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)))
        .authorizeHttpRequests(
            requests ->
                requests
                    .requestMatchers(HttpMethod.POST, "/api/accounts", "/api/session")
                    .permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/guests")
                    .permitAll()
                    // A page at another address has no session here, but brings a ticket.
                    .requestMatchers("/live")
                    .access(
                        (user, context) -> {
                          String ticket = context.getRequest().getParameter("ticket");
                          return new AuthorizationDecision(
                              ticket != null
                                  ? tickets.read(ticket).isPresent()
                                  : signedIn.authorize(user, context).isGranted());
                        })
                    .requestMatchers("/api/**")
                    .authenticated()
                    .requestMatchers("/actuator/health/**")
                    .permitAll()
                    // Metrics are for the monitoring system, which reads them on the server itself.
                    .requestMatchers("/actuator/**")
                    .access(
                        org.springframework.security.web.access
                            .IpAddressAuthorizationManager.hasIpAddress("127.0.0.1"))
                    // What remains are the files of the web page.
                    .anyRequest()
                    .permitAll())
        .build();
  }

  @Bean
  SecurityContextRepository contexts() {
    return new HttpSessionSecurityContextRepository();
  }

  @Bean
  PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder();
  }

  /** Signing in is done by AccountController. This keeps Spring from adding a user of its own. */
  @Bean
  UserDetailsService noOtherUsers() {
    return name -> {
      throw new UsernameNotFoundException(name);
    };
  }
}
