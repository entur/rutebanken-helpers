package org.entur.ror.permission;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

/**
 * The wire format of the Baba API, in one place, so that every transport adapter writes a request and reads an answer by
 * the same rules. An adapter makes the HTTP call and hands over the status and the body text; core has no HTTP.
 * <p>
 * The reading is strict where a mistake would widen access. An answer is a JSON array of role assignments, or for a user
 * one object or a list of one. A scalar of the wrong type is not turned into text, a field that is given twice and
 * anything after the answer make the answer not valid. A role assignment with a field that is not known (r, o, z, e)
 * may carry a limit that {@link RoleAssignment} does not model, so by default it grants nothing: it is left out, and a
 * warning names the fields (see {@link UnknownFields}). Messages never carry the body.
 */
public final class BabaWireFormat {

  private static final Logger LOGGER = LoggerFactory.getLogger(
    BabaWireFormat.class
  );
  private static final int MAX_LOGGED_NAMES = 5;
  private static final int MAX_LOGGED_NAME_LENGTH = 64;
  private static final JsonMapper MAPPER = JsonMapper
    .builder()
    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
    .build();

  /** What grants access is read without turning a number or a boolean into text. */
  private static final JsonMapper ASSIGNMENT_MAPPER = MAPPER
    .rebuild()
    .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
    .withCoercionConfig(
      LogicalType.Textual,
      config ->
        config
          .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
          .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
          .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail)
    )
    .build();

  private static final TypeReference<List<RoleAssignmentDto>> ROLE_ASSIGNMENTS =
    new TypeReference<>() {};

  /** What Baba sends for a role assignment, with the names of the fields that {@link RoleAssignment} does not have. */
  private static final class RoleAssignmentDto {

    public String r;
    public String o;
    public String z;
    public Map<String, List<String>> e;
    private final Set<String> unknown = new LinkedHashSet<>();

    @JsonAnySetter
    void unknown(String name, JsonNode ignored) {
      unknown.add(name);
    }
  }

  /** What the reader does with a role assignment that has a field {@link RoleAssignment} does not model. */
  public enum UnknownFields {
    /**
     * The assignment is left out and a warning is logged: it may carry a limit that cannot be applied, so it grants
     * nothing. The default of {@link #roleAssignments(int, String)}.
     */
    DROP_ASSIGNMENT,
    /** The field is ignored and the assignment is kept, as a decoder that does not fail on unknown fields does. */
    IGNORE,
  }

  private BabaWireFormat() {}

  /** The body of a request: the claims of the user, as the WebClient adapter sends them. */
  public static String requestBody(AuthenticatedUser user) {
    try {
      return MAPPER.writeValueAsString(user.toDTO());
    } catch (JacksonException e) {
      throw new IllegalStateException(
        "the claims of a user cannot be written as JSON",
        e
      );
    }
  }

  /** The answer to a role assignments question: a JSON array. A 204 says there are none. Unknown fields drop the assignment. */
  public static List<RoleAssignment> roleAssignments(int status, String body) {
    return roleAssignments(status, body, UnknownFields.DROP_ASSIGNMENT);
  }

  /**
   * The answer to a role assignments question, with the given treatment of fields that {@link RoleAssignment} does not
   * model. Only {@link UnknownFields#IGNORE} keeps such an assignment; any other value drops it.
   */
  public static List<RoleAssignment> roleAssignments(
    int status,
    String body,
    UnknownFields unknownFields
  ) {
    Objects.requireNonNull(unknownFields, "unknownFields");
    if (body.isBlank()) {
      if (status == 204) {
        return List.of();
      }
      throw bad("Baba's answer has no body");
    }
    List<RoleAssignmentDto> parsed;
    try {
      parsed = ASSIGNMENT_MAPPER.readValue(body, ROLE_ASSIGNMENTS);
    } catch (JacksonException e) {
      throw bad("Baba's answer is not a list of role assignments");
    }
    if (parsed == null) {
      throw bad("Baba's answer is not a list of role assignments");
    }
    List<RoleAssignment> result = new ArrayList<>();
    for (RoleAssignmentDto dto : parsed) {
      if (dto == null || dto.r == null) {
        throw bad("a role assignment of Baba has no role");
      }
      if (!dto.unknown.isEmpty() && unknownFields != UnknownFields.IGNORE) {
        LOGGER.warn(
          "Baba sent a role assignment with fields that are not known ({}), which grants nothing",
          loggable(List.copyOf(dto.unknown))
        );
        continue;
      }
      RoleAssignment roleAssignment = new RoleAssignment();
      roleAssignment.r = dto.r;
      roleAssignment.o = dto.o;
      roleAssignment.z = dto.z;
      roleAssignment.e = classifications(dto.e);
      result.add(roleAssignment);
    }
    return result;
  }

  /** The answer to a user question: one JSON object, or a list of one, as the WebClient adapter reads it. */
  public static BabaUser user(String body) {
    if (body.isBlank()) {
      throw bad("Baba's answer has no body");
    }
    JsonNode answer = parse(body);
    if (answer.isArray()) {
      if (answer.size() != 1) {
        throw bad("Baba did not answer with exactly one user");
      }
      answer = answer.get(0);
    }
    if (!answer.isObject()) {
      throw bad("Baba's answer is not a user");
    }
    try {
      return MAPPER.treeToValue(answer, BabaUser.class);
    } catch (JacksonException e) {
      throw bad("Baba's answer is not a user");
    }
  }

  private static JsonNode parse(String body) {
    try {
      return MAPPER.readTree(body);
    } catch (JacksonException e) {
      throw bad("Baba's answer is not JSON");
    }
  }

  /** The names come from Baba: few, short, and of characters that cannot break a log line. */
  private static String loggable(List<String> names) {
    return names
      .stream()
      .limit(MAX_LOGGED_NAMES)
      .map(name ->
        name
          .substring(0, Math.min(name.length(), MAX_LOGGED_NAME_LENGTH))
          .replaceAll("[^A-Za-z0-9_.-]", "?")
      )
      .collect(Collectors.joining(", "));
  }

  private static Map<String, List<String>> classifications(
    Map<String, List<String>> raw
  ) {
    if (raw == null) {
      return null;
    }
    for (List<String> codes : raw.values()) {
      if (codes == null || codes.contains(null)) {
        throw bad("entity classifications of Baba are not lists of text");
      }
    }
    return new LinkedHashMap<>(raw);
  }

  private static BabaException bad(String message) {
    return new BabaException(BabaException.Kind.BAD_RESPONSE, message);
  }
}
