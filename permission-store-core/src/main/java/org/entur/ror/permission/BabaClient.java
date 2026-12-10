package org.entur.ror.permission;

import java.util.List;
import org.rutebanken.helper.organisation.RoleAssignment;

/**
 * The questions that are put to Baba, over whatever transport. An implementation reports a failure as a
 * {@link BabaException}; it does not cache (see {@link CachingBabaClient}).
 */
public interface BabaClient {
  /** The role assignments of the user; empty if Baba has none. */
  List<RoleAssignment> roleAssignments(AuthenticatedUser user)
    throws BabaException;

  /** The Baba record of the user. Never null: no such user is a {@link BabaException}. */
  BabaUser user(AuthenticatedUser user) throws BabaException;
}
