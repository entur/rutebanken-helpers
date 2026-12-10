package org.entur.ror.permission;

import java.util.List;
import org.rutebanken.helper.organisation.RoleAssignment;

/**
 * A {@link BabaRoleAssignmentExtractor} that asks a {@link BabaClient}. Wrap the client in a {@link CachingBabaClient}
 * to keep answers. A {@link BabaException} is passed on to the caller.
 */
public class ClientBabaRoleAssignmentExtractor
  extends BabaRoleAssignmentExtractor {

  private final BabaClient client;

  public ClientBabaRoleAssignmentExtractor(BabaClient client) {
    this.client = client;
  }

  @Override
  protected List<RoleAssignment> userRoleAssignments(
    AuthenticatedUser subject
  ) {
    return client.roleAssignments(subject);
  }
}
