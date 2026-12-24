package grafioschtrader.research;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Compares names of funds and other securities that publishers spell differently, such as "RBS Market Access
 * RICI-Agriculture Index ETF (USD)" and "Market Access RICI Agriculture Index UCITS ETF". A fund keeps its name when
 * another company takes it over, except for the word in front.
 *
 * <p>
 * The comparison is strict where funds of one issuer differ: every word that distinguishes them has to occur in the
 * same order with no other word between, before or after, and neither currency nor treatment of income may contradict.
 * </p>
 */
public final class SecurityNames {

  /** Fewer distinguishing words are no name one can recognize in another spelling. */
  private static final int MIN_WORDS = 3;
  private static final int WORDS_FOR_LINE = 2;

  private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+(?:[&.'\u2019][\\p{L}\\p{N}]+)*");
  /** Joins two words into one name; any other character between them separates two statements. */
  private static final Pattern JOINED = Pattern.compile("[\\s\\u00A0(]*|[-\u2013/]");
  private static final Pattern PARENTHESES = Pattern.compile("\\(([^()]*)\\)");

  private static final Set<String> CURRENCIES = Set.of("usd", "eur", "chf", "gbp", "gbx", "jpy", "sek", "nok", "dkk",
      "cad", "aud", "hkd", "sgd", "cny", "pln");
  private static final Set<String> ACCUMULATING = Set.of("acc", "accumulating", "accumulation", "thesaurierend");
  private static final Set<String> DISTRIBUTING = Set.of("dist", "distributing", "distribution", "ausschüttend");
  /** Words that say what kind of instrument it is, not which one. */
  private static final Set<String> KINDS = Set.of("ucits", "etf", "etfs", "etc", "etn", "etp", "fund", "fonds", "index",
      "the", "share", "shares", "class", "plc", "sicav", "ag", "inc", "corp", "corporation", "ltd", "sa", "nv");
  /** Words that make another fund of it wherever they stand. */
  private static final Set<String> VARIANTS = Set.of("hedged", "short", "inverse", "leveraged", "enhanced");

  private SecurityNames() {
  }

  private record Word(String text, int start, int end, boolean lowerCase) {

    private boolean isGeneral() {
      return KINDS.contains(text) || isShareClass();
    }

    private boolean isShareClass() {
      return CURRENCIES.contains(text) || ACCUMULATING.contains(text) || DISTRIBUTING.contains(text);
    }
  }

  private static List<Word> words(String text) {
    List<Word> words = new ArrayList<>();
    Matcher matcher = WORD.matcher(text);
    while (matcher.find()) {
      words.add(new Word(matcher.group().toLowerCase(Locale.ROOT), matcher.start(), matcher.end(),
          Character.isLowerCase(matcher.group().charAt(0))));
    }
    return words;
  }

  /** The words that distinguish a security, in lower case. */
  private static List<String> distinguishing(String name) {
    return words(name).stream().filter(word -> !word.isGeneral()).map(Word::text).toList();
  }

  /** Whether enough words remain to recognize the security without the one in front, which names the issuer. */
  private static boolean isKnownWithoutIssuer(List<String> distinguishing) {
    return distinguishing.size() > MIN_WORDS;
  }

  /**
   * Finds a security in a text that may spell its name differently.
   *
   * @param text the text
   * @param name the name of the security, may be null
   * @return position of the name, empty when it does not occur or is too short to be recognized in another spelling
   */
  public static OptionalInt find(String text, String name) {
    List<String> wanted = name == null ? List.of() : distinguishing(name);
    if (wanted.size() < MIN_WORDS) {
      return OptionalInt.empty();
    }
    List<Word> words = words(text);
    Set<String> shareClass = words(name).stream().filter(Word::isShareClass).map(Word::text)
        .collect(Collectors.toSet());
    for (int from = 0; from < words.size(); from++) {
      if (isName(text, words, from, wanted, false, shareClass)
          || isKnownWithoutIssuer(wanted) && isName(text, words, from, wanted, true, shareClass)) {
        return OptionalInt.of(words.get(from).start());
      }
    }
    return OptionalInt.empty();
  }

  private static boolean isName(String text, List<Word> words, int from, List<String> wanted, boolean withoutIssuer,
      Set<String> shareClass) {
    int next = withoutIssuer ? 1 : 0;
    if (!words.get(from).text().equals(wanted.get(next)) || withoutIssuer && hasOtherIssuer(text, words, from)) {
      return false;
    }
    Set<String> stated = new HashSet<>();
    int at = from;
    for (; at < words.size() && next < wanted.size(); at++) {
      Word word = words.get(at);
      if (word.text().equals(wanted.get(next))) {
        next++;
      } else if (word.isGeneral()) {
        stated.add(word.text());
      } else {
        return false;
      }
    }
    while (at < words.size() && words.get(at).isGeneral() && isJoined(text, words, at)) {
      stated.add(words.get(at++).text());
    }
    boolean continues = at < words.size() && isJoined(text, words, at)
        && (!words.get(at).lowerCase() || VARIANTS.contains(words.get(at).text()));
    return next == wanted.size() && !continues && !contradicts(shareClass, stated);
  }

  /** A capitalized word directly before the name belongs to it and names another issuer than the expected one. */
  private static boolean hasOtherIssuer(String text, List<Word> words, int from) {
    return from > 0 && !words.get(from - 1).lowerCase() && isJoined(text, words, from);
  }

  private static boolean isJoined(String text, List<Word> words, int index) {
    return JOINED.matcher(text.substring(words.get(index - 1).end(), words.get(index).start())).matches();
  }

  private static boolean contradicts(Set<String> own, Set<String> stated) {
    return differ(own, stated, CURRENCIES) || hasAny(own, ACCUMULATING) && hasAny(stated, DISTRIBUTING)
        || hasAny(own, DISTRIBUTING) && hasAny(stated, ACCUMULATING);
  }

  private static boolean differ(Set<String> own, Set<String> stated, Set<String> among) {
    Set<String> common = new HashSet<>(own);
    common.retainAll(stated);
    return hasAny(own, among) && hasAny(stated, among) && !hasAny(common, among);
  }

  private static boolean hasAny(Set<String> words, Set<String> among) {
    return words.stream().anyMatch(among::contains);
  }

  /**
   * Whether a short text such as a link contains every word that distinguishes a security, in any order. The word of
   * the issuer may be missing as long as enough others remain.
   */
  public static boolean isNamedIn(String text, String name) {
    List<String> wanted = distinguishing(name);
    Set<String> stated = words(text).stream().map(Word::text).collect(Collectors.toSet());
    return !wanted.isEmpty()
        && stated.containsAll(isKnownWithoutIssuer(wanted) ? wanted.subList(1, wanted.size()) : wanted);
  }

  /** The name as others may write it: without hyphens and without the currency or share class in parentheses. */
  public static String forSearch(String name) {
    String text = PARENTHESES.matcher(name)
        .replaceAll(match -> words(match.group(1)).stream().allMatch(Word::isGeneral) ? " "
            : Matcher.quoteReplacement(match.group()));
    return text.replaceAll("(?<=\\p{L})-(?=\\p{L})", " ").replaceAll("\\s+", " ").strip();
  }

  /** {@link #forSearch(String)} without the word in front when it can be missing. */
  public static String forSearchWithoutIssuer(String name) {
    String text = forSearch(name);
    return isKnownWithoutIssuer(distinguishing(name)) ? text.substring(text.indexOf(' ') + 1) : text;
  }

  /** The end of the distinguishing words, which selects the lines about the security, null for a short name. */
  public static String forLines(String name) {
    List<String> words = distinguishing(name);
    return words.size() < MIN_WORDS ? null
        : String.join(" ", words.subList(words.size() - WORDS_FOR_LINE, words.size()));
  }
}
