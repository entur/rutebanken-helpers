package org.entur.oauth2;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;

/** Runs a request through the bearer token filter, as the container does, to see the status that it answers. */
public final class BearerTokenStatus {

  private BearerTokenStatus() {}

  /** The status that the filter answers when it authenticates a request with this Authorization header. */
  public static int statusOf(
    AuthenticationManagerResolver<HttpServletRequest> resolver,
    String authorization
  ) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
    request.addHeader("Authorization", authorization);
    MockHttpServletResponse response = new MockHttpServletResponse();
    try {
      new BearerTokenAuthenticationFilter(resolver)
        .doFilter(request, response, new MockFilterChain());
    } finally {
      SecurityContextHolder.clearContext();
    }
    return response.getStatus();
  }
}
