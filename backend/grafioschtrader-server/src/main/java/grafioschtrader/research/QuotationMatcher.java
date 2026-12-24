package grafioschtrader.research;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Finds dates and numbers in the text of a source, in the notations publishers use. Every method returns the position
 * of the value, so that a long quotation can be cut around it.
 */
public final class QuotationMatcher {

  /** Largest length of a stored quotation. */
  public static final int MAX_QUOTATION = 500;
  /** Characters kept before the value a quotation is cut around. */
  private static final int BEFORE_VALUE = 150;

  private static final double TOLERANCE = 1e-9;

  /** Languages in which the month of a date may be written out. */
  private static final List<Locale> LANGUAGES = List.of(Locale.ENGLISH, Locale.GERMAN, Locale.FRENCH, Locale.ITALIAN,
      Locale.forLanguageTag("es"), Locale.forLanguageTag("nl"));

  /** A number that is no part of a word or identifier; a currency code may stand directly before it. */
  private static final Pattern NUMBER = Pattern
      .compile("(?:(?<![\\p{L}\\p{N}.,])|(?<=(?<![A-Z])[A-Z]{3}))\\d+(?:[.,'\u2019]\\d+)*(?![\\p{L}\\p{N}])");
  private static final Pattern THOUSANDS = Pattern
      .compile("\\d{1,3}(?:([.,'\u2019])\\d{3})(?:\\1\\d{3})*(?:[.,]\\d+)?");

  private static final List<String> SMALL_NUMBERS = List.of("one", "two", "three", "four", "five", "six", "seven",
      "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen",
      "nineteen");
  private static final List<String> TENS = List.of("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty",
      "ninety");
  private static final Map<String, Integer> WORDS = words();
  private static final Pattern WORD = Pattern
      .compile("(?i)\\b(?:(" + String.join("|", TENS) + ")(?:[- ](" + String.join("|", SMALL_NUMBERS.subList(0, 9))
          + "))?|(" + String.join("|", SMALL_NUMBERS) + "|hundred|each|every|per))\\b");

  private static final Pattern ONE_FOR_ONE = Pattern
      .compile("(?i)\\bone[- ]for[- ]one\\b|(?<![\\d.,])1 ?(?::|-?for-?|-?to-?| for | to ) ?1(?![\\d.,])");
  private static final Pattern UNCHANGED = Pattern.compile(
      "(?i)\\b(?:unchanged|same number|not (?:be )?(?:change|changed|affect|affected)|no change|unver\u00e4ndert)\\b");
  private static final Pattern UNITS = Pattern
      .compile("(?i)\\b(?:number of (?:\\w+ ){0,3}(?:shares|units|securities)|same number|St\u00fcckzahl|Anzahl)\\b");

  private QuotationMatcher() {
  }

  private static Map<String, Integer> words() {
    Map<String, Integer> words = new HashMap<>(Map.of("hundred", 100, "each", 1, "every", 1, "per", 1));
    for (int i = 0; i < SMALL_NUMBERS.size(); i++) {
      words.put(SMALL_NUMBERS.get(i), i + 1);
    }
    for (int i = 0; i < TENS.size(); i++) {
      words.put(TENS.get(i), 20 + 10 * i);
    }
    return words;
  }

  /** Position of a date in numeric form or with its month written out. */
  public static OptionalInt date(String text, LocalDate date) {
    String day = "0?" + date.getDayOfMonth();
    String month = "0?" + date.getMonthValue();
    String year = String.valueOf(date.getYear());
    String name = "(?:" + monthNames(date).stream().map(Pattern::quote).collect(Collectors.joining("|")) + ")\\.?";
    String separator = " ?[-./] ?";
    Pattern pattern = Pattern
        .compile("(?iu)(?<![\\p{L}\\p{N}])(?:"
            + String.join("|", year + separator + month + separator + day, day + separator + month + separator + year,
                month + separator + day + separator + year, String.format("%tY%<tm%<td", date),
                name + "[- ]" + day + "(?:st|nd|rd|th)?,?[- ]" + year,
                day + "(?:st|nd|rd|th|er|\\.)?[- ](?:of |de )?" + name + ",?[- ](?:de )?" + year)
            + ")(?![\\p{L}\\p{N}])");
    return first(pattern.matcher(text));
  }

  /** Position of a month with its year, with or without a day. */
  public static OptionalInt month(String text, YearMonth month) {
    String number = "0?" + month.getMonthValue();
    String name = "(?:" + monthNames(month.atDay(1)).stream().map(Pattern::quote).collect(Collectors.joining("|"))
        + ")\\.?";
    return first(Pattern
        .compile("(?iu)(?<![\\p{L}\\p{N}])(?:"
            + String.join("|", name + "[- ](?:[0-3]?\\d(?:st|nd|rd|th)?,?[- ])?" + month.getYear(),
                month.getYear() + " ?[-./] ?" + number + "(?: ?[-./] ?[0-3]?\\d)?",
                "(?:[0-3]?\\d ?[-./] ?)?" + number + " ?[-./] ?" + month.getYear())
            + ")(?![\\p{L}\\p{N}])")
        .matcher(text));
  }

  private static Set<String> monthNames(LocalDate date) {
    Set<String> names = new TreeSet<>((a, b) -> a.length() == b.length() ? a.compareTo(b) : b.length() - a.length());
    for (Locale language : LANGUAGES) {
      for (TextStyle style : List.of(TextStyle.FULL, TextStyle.SHORT, TextStyle.FULL_STANDALONE)) {
        names.add(date.getMonth().getDisplayName(style, language).replace(".", "").toLowerCase(language));
      }
    }
    names.add(date.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH).substring(0, 3).toLowerCase(Locale.ROOT));
    return names;
  }

  /** Position of a number written in digits or as an English word; "each", "every" and "per" stand for one. */
  public static OptionalInt number(String text, double value) {
    Matcher digits = NUMBER.matcher(text);
    while (digits.find()) {
      if (isNumber(digits.group(), value)) {
        return OptionalInt.of(digits.start());
      }
    }
    Matcher words = WORD.matcher(text);
    while (words.find()) {
      int number = words.group(1) == null ? WORDS.get(words.group(3).toLowerCase(Locale.ROOT))
          : WORDS.get(words.group(1).toLowerCase(Locale.ROOT))
              + (words.group(2) == null ? 0 : WORDS.get(words.group(2).toLowerCase(Locale.ROOT)));
      if (number == value) {
        return OptionalInt.of(words.start());
      }
    }
    return OptionalInt.empty();
  }

  /** A single separator before three digits can mean thousands or decimals, so both readings count. */
  private static boolean isNumber(String token, double value) {
    Matcher grouped = THOUSANDS.matcher(token);
    if (grouped.matches()) {
      String thousands = grouped.group(1);
      if (isSame(token.replace(thousands, "").replace(',', '.'), value)) {
        return true;
      }
    }
    String decimal = token.replace(',', '.');
    return decimal.indexOf('.') == decimal.lastIndexOf('.') && isSame(decimal, value);
  }

  private static boolean isSame(String number, double value) {
    try {
      return Math.abs(Double.parseDouble(number) - value) <= TOLERANCE * Math.max(1, Math.abs(value));
    } catch (NumberFormatException _) {
      return false;
    }
  }

  /** Position of a statement that the number of units stays the same. */
  public static OptionalInt unchangedUnits(String text) {
    OptionalInt oneForOne = first(ONE_FOR_ONE.matcher(text));
    return oneForOne.isPresent() || !UNITS.matcher(text).find() ? oneForOne : first(UNCHANGED.matcher(text));
  }

  /** Position of a text that stands as whole words; a line of the source may end between two of them. */
  public static OptionalInt word(String text, String word) {
    return first(Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])" + anySpace(word) + "(?![\\p{L}\\p{N}])").matcher(text));
  }

  private static String anySpace(String text) {
    return Pattern.compile("\\s+").splitAsStream(text).map(Pattern::quote).collect(Collectors.joining("\\s+"));
  }

  private static OptionalInt first(Matcher matcher) {
    return matcher.find() ? OptionalInt.of(matcher.start()) : OptionalInt.empty();
  }

  /** Shortens a quotation around the position of the value it proves. */
  public static String cut(String text, int position) {
    return cut(text, position, MAX_QUOTATION);
  }

  /** Shortens a quotation to a given length, at least {@link #BEFORE_VALUE} and the length of the value. */
  public static String cut(String text, int position, int length) {
    if (text.length() <= length) {
      return text;
    }
    int start = Math.clamp(position - BEFORE_VALUE, 0, text.length() - length);
    return text.substring(start, start + length);
  }
}
