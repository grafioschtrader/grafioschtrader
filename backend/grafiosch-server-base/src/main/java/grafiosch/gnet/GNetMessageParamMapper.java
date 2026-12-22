package grafiosch.gnet;

import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import grafiosch.entities.GNetMessage.GNetMessageParam;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Converts between flat {@link GNetMessageParam} maps and typed GTNet payload models, validates those models with
 * Jakarta Bean Validation, and parses exchange-kind parameter values.
 */
@Component
public class GNetMessageParamMapper {

  private final ObjectMapper objectMapper;
  private final Validator validator;
  private final ExchangeKindTypeRegistry exchangeKindTypeRegistry;

  public GNetMessageParamMapper(ObjectMapper objectMapper, Validator validator,
      ExchangeKindTypeRegistry exchangeKindTypeRegistry) {
    this.objectMapper = objectMapper;
    this.validator = validator;
    this.exchangeKindTypeRegistry = exchangeKindTypeRegistry;
  }

  /**
   * Serializes a simple message POJO into a parameter map suitable for persistence in {@code GNetMessage}.
   *
   * @param msgPojo the POJO whose fields become string parameter entries
   * @return parameter map keyed by property name
   */
  public Map<String, GNetMessageParam> convertPojoToMap(Object msgPojo) {
    Map<String, String> fhMap = objectMapper.convertValue(msgPojo, new TypeReference<Map<String, String>>() {
    });
    Map<String, GNetMessageParam> msgMap = new HashMap<>();
    for (Map.Entry<String, String> entry : fhMap.entrySet()) {
      msgMap.put(entry.getKey(), new GNetMessageParam(entry.getValue()));
    }
    return msgMap;
  }

  /**
   * Deserializes a parameter map into a POJO using Jackson.
   *
   * @param clazz the target class
   * @param map   the parameter map
   * @param <T>   the target type
   * @return the populated POJO
   */
  public <T> T convertMapToPojo(Class<T> clazz, Map<String, GNetMessageParam> map) {
    Map<String, String> valueMap = map.entrySet().stream()
        .collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().getParamValue()));
    return objectMapper.convertValue(valueMap, clazz);
  }

  /**
   * Converts a {@code gnetMessageParamMap} to a typed model class with special handling for complex types.
   *
   * <p>
   * Handles:
   * <ul>
   * <li>Comma-separated strings &rarr; {@code Set<Enum>} or {@code Set<? extends IExchangeKindType>}</li>
   * <li>ISO-8601 strings (with or without trailing {@code Z}) &rarr; {@link LocalDateTime}</li>
   * <li>Single enum values and simple scalar fields</li>
   * </ul>
   * </p>
   *
   * @param clazz the target model class
   * @param map   the parameter map from the request
   * @param <T>   the model type
   * @return the instantiated and populated model object
   */
  public <T> T convertMapToTypedModel(Class<T> clazz, Map<String, GNetMessageParam> map) {
    try {
      T instance = clazz.getDeclaredConstructor().newInstance();

      for (Field field : clazz.getFields()) {
        GNetMessageParam param = map.get(field.getName());
        if (param == null || param.getParamValue() == null) {
          continue;
        }
        Object convertedValue = convertFieldValue(field, param.getParamValue());
        if (convertedValue != null) {
          field.set(instance, convertedValue);
        }
      }

      return instance;
    } catch (Exception e) {
      throw new IllegalArgumentException("Failed to convert map to " + clazz.getSimpleName() + ": " + e.getMessage(),
          e);
    }
  }

  /**
   * Validates a model object using Jakarta Bean Validation.
   *
   * @param model the model to validate
   * @throws ConstraintViolationException if validation fails
   */
  public void validateModel(Object model) {
    Set<ConstraintViolation<Object>> violations = validator.validate(model);
    if (!violations.isEmpty()) {
      throw new ConstraintViolationException(violations);
    }
  }

  /**
   * Parses the entity kinds a stored message names.
   *
   * <p>
   * An unresolvable set yields the empty set, never a default. Substituting the syncable kinds is how a request for one
   * kind used to grant both, in both directions; a message whose kinds cannot be read has to fail rather than be
   * guessed at.
   * </p>
   *
   * @param paramMap the parameter map of a locally stored message
   * @return the kinds it names, possibly empty
   */
  public Set<IExchangeKindType> parseEntityKinds(Map<String, GNetMessageParam> paramMap) {
    if (paramMap == null) {
      return Set.of();
    }
    GNetMessageParam param = paramMap.get(ExchangeKindTypeRegistry.ENTITY_KINDS_PARAM);
    return param == null ? Set.of() : exchangeKindTypeRegistry.parseAll(param.getParamValue());
  }

  @SuppressWarnings({ "unchecked", "rawtypes" })
  private Object convertFieldValue(Field field, String value) {
    if (Set.class.isAssignableFrom(field.getType())) {
      return convertSetField(field, value);
    }
    if (LocalDateTime.class.isAssignableFrom(field.getType())) {
      return value.endsWith("Z") ? LocalDateTime.ofInstant(Instant.parse(value), ZoneOffset.UTC)
          : LocalDateTime.parse(value);
    }
    if (field.getType().isEnum()) {
      return Enum.valueOf((Class<Enum>) field.getType(), value);
    }
    return objectMapper.convertValue(value, field.getType());
  }

  @SuppressWarnings({ "unchecked", "rawtypes" })
  private Object convertSetField(Field field, String value) {
    ParameterizedType paramType = (ParameterizedType) field.getGenericType();
    Type typeArg = paramType.getActualTypeArguments()[0];
    Class<?> elementClass = resolveTypeArg(typeArg);
    if (elementClass != null && elementClass.isEnum()) {
      Set enumSet = EnumSet.noneOf((Class<Enum>) elementClass);
      for (String enumName : value.split(",")) {
        String trimmed = enumName.trim();
        if (!trimmed.isEmpty()) {
          enumSet.add(Enum.valueOf((Class<Enum>) elementClass, trimmed));
        }
      }
      return enumSet;
    }
    if (elementClass != null && elementClass.isInterface() && IExchangeKindType.class.isAssignableFrom(elementClass)) {
      Set<IExchangeKindType> kindSet = new LinkedHashSet<>();
      for (String enumName : value.split(",")) {
        String trimmed = enumName.trim();
        if (!trimmed.isEmpty()) {
          IExchangeKindType kind = exchangeKindTypeRegistry.getByName(trimmed);
          if (kind != null) {
            kindSet.add(kind);
          }
        }
      }
      return kindSet;
    }
    return null;
  }

  private Class<?> resolveTypeArg(Type typeArg) {
    if (typeArg instanceof Class<?> concreteClass) {
      return concreteClass;
    }
    if (typeArg instanceof WildcardType wildcard) {
      Type[] upperBounds = wildcard.getUpperBounds();
      if (upperBounds.length == 1 && upperBounds[0] instanceof Class<?> upperClass) {
        return upperClass;
      }
    }
    return null;
  }
}
