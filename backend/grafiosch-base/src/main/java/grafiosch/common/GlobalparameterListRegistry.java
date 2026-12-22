package grafiosch.common;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import grafiosch.dto.ValueKeyHtmlSelectOptions;

/**
 * The global parameters whose string value is a comma-separated selection out of a fixed set of names, with the names
 * each of them admits. An application registers its parameters at startup.
 *
 * <p>
 * The set comes from an enum of the application and is too long for the pattern of an input rule. The dialog of the
 * global settings offers the registered names as a multiple selection, and saving refuses any other name: a misspelled
 * one would otherwise be ignored without a trace. An empty value is a valid selection of nothing.
 * </p>
 */
public abstract class GlobalparameterListRegistry {

  private static final Map<String, List<ValueKeyHtmlSelectOptions>> OPTIONS = new ConcurrentHashMap<>();

  private GlobalparameterListRegistry() {
  }

  /**
   * Registers a parameter, replacing an earlier registration of the same name.
   *
   * @param propertyName name of the global parameter
   * @param names        admitted names; the translation key of each is the name in upper case
   */
  public static void register(String propertyName, List<String> names) {
    OPTIONS.put(propertyName,
        names.stream().map(name -> new ValueKeyHtmlSelectOptions(name, name.toUpperCase(Locale.ROOT))).toList());
  }

  /**
   * @param propertyName name of a global parameter
   * @return the admitted names with their translation keys, or null when the parameter is no selection
   */
  public static List<ValueKeyHtmlSelectOptions> getOptions(String propertyName) {
    return propertyName == null ? null : OPTIONS.get(propertyName);
  }

  /**
   * @param options admitted names of the parameter
   * @param value   comma-separated selection as it would be stored
   * @return true when the value is empty or lists admitted names only, each once and without surrounding spaces
   */
  public static boolean isValid(List<ValueKeyHtmlSelectOptions> options, String value) {
    if (value == null) {
      return false;
    }
    if (value.isEmpty()) {
      return true;
    }
    var open = options.stream().map(option -> option.key).collect(Collectors.toCollection(HashSet::new));
    return Arrays.stream(value.split(",", -1)).allMatch(open::remove);
  }
}
