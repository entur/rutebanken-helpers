package org.entur.ror.permission;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The JSON of the Baba API: the body of a request, and a strict reading of the answers. A role assignment with a field
 * that is not known (r, o, z, e) may carry a limit that {@link RoleAssignment} does not model, so it grants nothing: it
 * is left out, and a warning names the fields. A field that is given twice, and anything after the answer, make the
 * answer not valid. Messages never carry the body.
 */
public final class BabaJson {

  private static final Logger LOGGER = LoggerFactory.getLogger(BabaJson.class);
  private static final Set<String> KNOWN_FIELDS = Set.of("r", "o", "z", "e");
  private static final int MAX_LOGGED_NAMES = 5;
  private static final int MAX_LOGGED_NAME_LENGTH = 64;
  private static final JsonMapper MAPPER = JsonMapper
    .builder()
    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
    .build();

  private BabaJson() {}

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

  public static List<RoleAssignment> roleAssignments(
    int status,
    String contentType,
    String body
  ) {
    List<RoleAssignment> result = new ArrayList<>();
    for (JsonNode value : values(status, contentType, body)) {
      if (!value.isObject()) {
        throw bad(
          "Baba's answer holds something that is not a role assignment"
        );
      }
      JsonNode role = value.get("r");
      if (role == null || !role.isString()) {
        throw bad("a role assignment of Baba has no role");
      }
      List<String> unknown = value
        .propertyNames()
        .stream()
        .filter(name -> !KNOWN_FIELDS.contains(name))
        .toList();
      if (!unknown.isEmpty()) {
        LOGGER.warn(
          "Baba sent a role assignment with fields that are not known ({}), which grants nothing",
          loggable(unknown)
        );
        continue;
      }
      RoleAssignment roleAssignment = new RoleAssignment();
      roleAssignment.r = role.stringValue();
      roleAssignment.o = text(value, "o", "an organisation");
      roleAssignment.z = text(value, "z", "an area");
      roleAssignment.e = entities(value.get("e"));
      result.add(roleAssignment);
    }
    return result;
  }

  public static BabaUser user(int status, String contentType, String body) {
    List<JsonNode> values = values(status, contentType, body);
    if (values.size() != 1) {
      throw bad("Baba did not answer with exactly one user");
    }
    if (!values.get(0).isObject()) {
      throw bad("Baba's answer is not a user");
    }
    try {
      return MAPPER.treeToValue(values.get(0), BabaUser.class);
    } catch (JacksonException e) {
      throw bad("Baba's answer is not a user");
    }
  }

  /** A JSON array, or one value on each line. */
  private static List<JsonNode> values(
    int status,
    String contentType,
    String body
  ) {
    if (body.isBlank()) {
      // A stream of objects with none in it is empty, and a 204 says there is nothing;
      // any other answer with no body is not an answer.
      if (status == 204 || isNdjson(contentType)) {
        return List.of();
      }
      throw bad("Baba's answer has no body");
    }
    try {
      if (body.stripLeading().startsWith("[")) {
        List<JsonNode> values = new ArrayList<>();
        MAPPER.readTree(body).forEach(values::add);
        return values;
      }
      return MAPPER
        .readerFor(JsonNode.class)
        .<JsonNode>readValues(body)
        .readAll();
    } catch (JacksonException e) {
      throw bad("Baba's answer is not JSON");
    }
  }

  private static boolean isNdjson(String contentType) {
    return (
      contentType != null &&
      contentType.toLowerCase(Locale.ROOT).contains("ndjson")
    );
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

  private static String text(JsonNode value, String name, String what) {
    JsonNode node = value.get(name);
    if (node == null || node.isNull()) {
      return null;
    }
    if (!node.isString()) {
      throw bad("a role assignment of Baba has " + what + " that is not text");
    }
    return node.stringValue();
  }

  private static Map<String, List<String>> entities(JsonNode raw) {
    if (raw == null || raw.isNull()) {
      return null;
    }
    if (!raw.isObject()) {
      throw bad(
        "a role assignment of Baba has entity classifications that are not an object"
      );
    }
    Map<String, List<String>> result = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> entry : raw.properties()) {
      if (!entry.getValue().isArray()) {
        throw bad("entity classifications of Baba are not a list");
      }
      List<String> codes = new ArrayList<>();
      for (JsonNode code : entry.getValue()) {
        if (!code.isString()) {
          throw bad("an entity classification of Baba is not text");
        }
        codes.add(code.stringValue());
      }
      result.put(entry.getKey(), codes);
    }
    return result;
  }

  private static BabaException bad(String message) {
    return new BabaException(BabaException.Kind.BAD_RESPONSE, message);
  }
}
