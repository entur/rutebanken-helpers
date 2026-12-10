package org.entur.ror.permission;

import java.util.List;
import org.rutebanken.helper.organisation.RoleAssignment;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The body of a request to Baba and the reading of its answers, the same for every adapter. An adapter makes the HTTP call
 * and hands over the status and the body text; core has no HTTP.
 * <p>
 * A role assignment with a field that {@link RoleAssignment} does not model fails the whole answer:
 * a field that Baba adds may restrict a role, and an assignment read without it would grant too much. A user is read
 * leniently, since only its names are used. No message carries the body of an answer.
 */
public final class BabaWireFormat {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final JsonMapper ASSIGNMENT_MAPPER = MAPPER
    .rebuild()
    .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
    .build();
  private static final TypeReference<List<RoleAssignment>> ROLE_ASSIGNMENTS =
    new TypeReference<>() {};

  private BabaWireFormat() {}

  public static String requestBody(AuthenticatedUser user) {
    return MAPPER.writeValueAsString(user.toDTO());
  }

  /** The answer to a role assignments question: a JSON array. A 204 says there are none. */
  public static List<RoleAssignment> roleAssignments(int status, String body) {
    if (body.isBlank()) {
      if (status == 204) {
        return List.of();
      }
      throw bad("Baba's answer has no body");
    }
    List<RoleAssignment> parsed;
    try {
      parsed = ASSIGNMENT_MAPPER.readValue(body, ROLE_ASSIGNMENTS);
    } catch (JacksonException e) {
      throw bad("Baba's answer is not a list of role assignments");
    }
    if (
      parsed == null ||
      parsed
        .stream()
        .anyMatch(roleAssignment ->
          roleAssignment == null || roleAssignment.r == null
        )
    ) {
      throw bad("Baba's answer has a role assignment with no role");
    }
    return parsed;
  }

  /** The answer to a user question: one JSON object, or a list of one. */
  public static BabaUser user(String body) {
    if (body.isBlank()) {
      throw bad("Baba's answer has no body");
    }
    try {
      JsonNode answer = MAPPER.readTree(body);
      if (answer.isArray()) {
        if (answer.size() != 1) {
          throw bad("Baba did not answer with exactly one user");
        }
        answer = answer.get(0);
      }
      if (!answer.isObject()) {
        throw bad("Baba's answer is not a user");
      }
      return MAPPER.treeToValue(answer, BabaUser.class);
    } catch (JacksonException e) {
      throw bad("Baba's answer is not a user");
    }
  }

  private static BabaException bad(String message) {
    return new BabaException(BabaException.Kind.BAD_RESPONSE, message);
  }
}
