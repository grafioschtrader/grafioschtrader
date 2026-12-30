package grafioschtrader.connector.instrument.generic;

import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.exc.InvalidFormatException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the draft of a generic connector and its test case. Anything the contract does not know is refused with the
 * path of the field: a misspelled name that is silently dropped would leave a connector that behaves differently from
 * what its author believes.
 */
public final class ConnectorDraftReader {

  private static final JsonMapper MAPPER = JsonMapper.builder()
      .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).enable(EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
      .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).build();

  private ConnectorDraftReader() {
  }

  /**
   * Reads a draft.
   *
   * @param values the fields as the client sent them
   * @throws ConnectorDraftException when a field is unknown or has the wrong type
   */
  public static ConnectorDraft readDraft(Map<String, Object> values) {
    return read(values, ConnectorDraft.class, "draft");
  }

  /**
   * Reads a test case, see {@link #readDraft}.
   *
   * @param values the fields as the client sent them, null for none
   */
  public static ConnectorTestCase readTestCase(Map<String, Object> values) {
    return values == null ? new ConnectorTestCase(null, null, null) : read(values, ConnectorTestCase.class, "testCase");
  }

  /**
   * Reads the fields a client sent as a type and refuses whatever the type does not know.
   *
   * @param values the fields as the client sent them
   * @param type   the type to read
   * @param root   name of the parameter, the path of an error that concerns no single field
   * @throws ConnectorDraftException when a field is unknown or has the wrong type
   */
  public static <T> T read(Map<String, Object> values, Class<T> type, String root) {
    if (values == null) {
      throw ConnectorDraftException.invalid(root, "gt.connector.draft.required");
    }
    try {
      return MAPPER.convertValue(values, type);
    } catch (UnrecognizedPropertyException e) {
      throw ConnectorDraftException.invalid(path(e, root), "gt.connector.draft.unknown.field",
          e.getKnownPropertyIds().stream().map(String::valueOf).sorted().collect(Collectors.joining(", ")));
    } catch (InvalidFormatException e) {
      if (e.getTargetType() != null && e.getTargetType().isEnum()) {
        throw ConnectorDraftException.invalid(path(e, root), "gt.connector.draft.allowed.values",
            Arrays.stream(e.getTargetType().getEnumConstants()).map(value -> ((Enum<?>) value).name())
                .collect(Collectors.joining(", ")));
      }
      throw ConnectorDraftException.invalid(path(e, root), "gt.connector.draft.wrong.type");
    } catch (DatabindException e) {
      throw ConnectorDraftException.invalid(path(e, root), "gt.connector.draft.wrong.type");
    } catch (JacksonException e) {
      throw ConnectorDraftException.invalid(root, "gt.connector.draft.wrong.type");
    }
  }

  private static String path(DatabindException e, String root) {
    StringBuilder path = new StringBuilder();
    for (JacksonException.Reference reference : e.getPath()) {
      if (reference.getPropertyName() == null) {
        path.append('[').append(reference.getIndex()).append(']');
      } else {
        path.append(path.isEmpty() ? "" : ".").append(reference.getPropertyName());
      }
    }
    return path.isEmpty() ? root : path.toString();
  }
}
