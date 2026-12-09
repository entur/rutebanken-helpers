package org.entur.ror.permission.restclient;

import org.entur.ror.permission.BabaException;

/**
 * The bearer token that this service uses to call Baba (a token of its own, not the token of the caller it asks about).
 */
public interface BabaTokenSupplier {
  /**
   * The token to use now.
   *
   * @throws BabaException of kind {@code UNAUTHORIZED} when there is no token; the message must not carry credentials
   */
  String token() throws BabaException;

  /**
   * Baba refused {@code refused}: forget it, if it is still the token in use, so that the next {@link #token()} is a new one.
   * An implementation must drop the refused token; otherwise a 401 is repeated with the same token.
   */
  default void invalidate(String refused) {}
}
