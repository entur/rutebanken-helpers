package org.entur.ror.permission;

import org.jspecify.annotations.Nullable;
import org.rutebanken.helper.organisation.user.UserInfoExtractor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * A {@link UserInfoExtractor} for the current {@link JwtAuthenticationToken} that asks a {@link BabaClient}. Wrap the
 * client in a {@link CachingBabaClient} to keep answers.
 */
public class ClientBabaUserInfoExtractor implements UserInfoExtractor {

  private final BabaClient client;

  public ClientBabaUserInfoExtractor(BabaClient client) {
    this.client = client;
  }

  @Override
  @Nullable
  public String getPreferredName() {
    BabaUser babaUser = currentUser();
    if (babaUser == null) {
      return null;
    }
    if (babaUser.isClient) {
      return babaUser.username + " (API Client)";
    }
    BabaContactDetails details = babaUser.contactDetails;
    if (details == null) {
      return babaUser.username;
    }
    return details.firstName + " " + details.lastName;
  }

  @Override
  @Nullable
  public String getPreferredUsername() {
    BabaUser babaUser = currentUser();
    if (babaUser == null) {
      return null;
    }
    if (babaUser.isClient) {
      return babaUser.username + " (API Client)";
    }
    return babaUser.username;
  }

  @Nullable
  private BabaUser currentUser() {
    Authentication authentication = SecurityContextHolder
      .getContext()
      .getAuthentication();
    if (
      !(authentication instanceof JwtAuthenticationToken jwtAuthenticationToken)
    ) {
      return null;
    }
    return client.user(AuthenticatedUser.of(jwtAuthenticationToken));
  }
}
