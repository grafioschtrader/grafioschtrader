package grafioschtrader.mcp.help;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import grafioschtrader.mcp.help.HelpIndexDocument.HelpIndexPage;
import grafioschtrader.mcp.help.HelpSectionExtractor.HelpSection;

/**
 * The searchable documentation of one language, held in memory and never changed. The sections are ranked with BM25;
 * the title of the page and the heading of the section weigh more than the text.
 *
 * <p>
 * German compounds words, so a German term also finds the words it is part of and the words it consists of, with half
 * the weight: "Kursalarm" finds "Alarm".
 * </p>
 */
public final class HelpSearchIndex {

  private static final double K1 = 1.2;
  private static final double B = 0.75;
  private static final int WEIGHT_TITLE = 3;
  private static final int WEIGHT_HEADING = 3;
  private static final double COMPOUND_FACTOR = 0.5;
  private static final int COMPOUND_MIN_LENGTH = 5;
  private static final int MIN_STEM_LENGTH = 4;
  /** A section with a shorter text says nothing. */
  private static final int MIN_SECTION_LENGTH = 21;
  private static final int MAX_SECTIONS_PER_PAGE = 2;

  private static final String GERMAN = "de";
  private static final String ENGLISH = "en";
  private static final Pattern DIACRITICS = Pattern.compile("\\p{Mn}+");
  private static final Pattern SEPARATOR = Pattern.compile("[^a-z0-9]+");
  private static final Map<String, List<String>> SUFFIXES = Map.of(GERMAN,
      List.of("ungen", "ung", "ern", "en", "er", "es", "em", "e", "n", "s"), ENGLISH,
      List.of("ings", "ing", "ies", "es", "ed", "s"));
  private static final Map<String, Set<String>> STOP_WORDS = Map.of(GERMAN, Set.of("""
      der die das und ein eine einen wie ich ist im in auf zu von mit fur den dem des kann man wird nicht sich mein \
      meine was warum wo bei als es""".split(" ")), ENGLISH, Set.of("""
      the a an and how do i is in on to of with for can my what why where it as be""".split(" ")));

  /** A section found, with the page it belongs to. */
  public record Hit(HelpIndexPage page, HelpSection section, double score) {
  }

  private record IndexedSection(HelpIndexPage page, HelpSection section, int length) {
  }

  private record Posting(int section, int frequency) {
  }

  private final String language;
  private final String generated;
  private final List<IndexedSection> sections = new ArrayList<>();
  private final Map<String, List<Posting>> postings = new HashMap<>();
  private final Map<String, HelpIndexPage> pages = new HashMap<>();
  private final double averageLength;

  /**
   * Builds the index.
   *
   * @param language the language of the pages, {@code de} or {@code en}
   * @param document the pages
   */
  public HelpSearchIndex(String language, HelpIndexDocument document) {
    this.language = language;
    this.generated = document.generated();
    for (HelpIndexPage page : document.pages()) {
      pages.put(page.url(), page);
      HelpSectionExtractor.sections(page).stream().filter(s -> s.text().length() >= MIN_SECTION_LENGTH)
          .forEach(s -> add(page, s));
    }
    this.averageLength = sections.stream().mapToInt(IndexedSection::length).average().orElse(1);
  }

  /** When the manual was built, as its index file states it. */
  public String getGenerated() {
    return generated;
  }

  /**
   * Searches the sections.
   *
   * @param query the question or its keywords
   * @param limit the most hits to return
   * @return the best sections first, at most two of one page
   */
  public List<Hit> search(String query, int limit) {
    double[] scores = new double[sections.size()];
    tokens(query).forEach(token -> addScores(token, scores));
    Map<String, Integer> hitsByPage = new HashMap<>();
    return IntStream.range(0, scores.length).filter(i -> scores[i] > 0).boxed()
        .sorted(Comparator.comparingDouble((Integer i) -> -scores[i]))
        .filter(i -> hitsByPage.merge(sections.get(i).page().url(), 1, Integer::sum) <= MAX_SECTIONS_PER_PAGE)
        .limit(limit).map(i -> new Hit(sections.get(i).page(), sections.get(i).section(), scores[i])).toList();
  }

  /**
   * Finds a page by its address. The anchor is ignored, and so is a trailing {@code index.html}.
   *
   * @param url the address, as a hit of the search names it
   * @return the page, empty when the index does not hold it
   */
  public Optional<HelpIndexPage> findPage(String url) {
    String key = url.strip().replaceFirst("#.*$", "").replaceFirst("/index\\.html$", "/");
    return Optional.ofNullable(pages.getOrDefault(key, pages.get(key + "/")));
  }

  private void add(HelpIndexPage page, HelpSection section) {
    Map<String, Integer> frequencies = new HashMap<>();
    count(frequencies, page.title(), WEIGHT_TITLE);
    count(frequencies, section.heading(), WEIGHT_HEADING);
    count(frequencies, String.join(" ", page.path()), 1);
    count(frequencies, section.text(), 1);
    int number = sections.size();
    frequencies.forEach((term, frequency) -> postings.computeIfAbsent(term, _ -> new ArrayList<>())
        .add(new Posting(number, frequency)));
    sections.add(new IndexedSection(page, section, frequencies.values().stream().mapToInt(Integer::intValue).sum()));
  }

  private void count(Map<String, Integer> frequencies, String text, int weight) {
    tokens(text).forEach(term -> frequencies.merge(term, weight, Integer::sum));
  }

  private void addScores(String token, double[] scores) {
    Map<String, Double> terms = matchingTerms(token);
    if (terms.isEmpty()) {
      return;
    }
    double[] frequencies = new double[scores.length];
    terms.forEach((term, factor) -> postings.get(term)
        .forEach(p -> frequencies[p.section()] += p.frequency() * factor));
    int n = postings.containsKey(token) ? postings.get(token).size()
        : terms.keySet().stream().mapToInt(term -> postings.get(term).size()).min().orElseThrow();
    double idf = Math.log(1 + (scores.length - n + 0.5) / (n + 0.5));
    for (int i = 0; i < scores.length; i++) {
      double f = frequencies[i];
      if (f > 0) {
        scores[i] += idf * f * (K1 + 1) / (f + K1 * (1 - B + B * sections.get(i).length() / averageLength));
      }
    }
  }

  /** The indexed terms a token of the query stands for, with the factor their frequency counts with. */
  private Map<String, Double> matchingTerms(String token) {
    Map<String, Double> terms = new HashMap<>();
    if (GERMAN.equals(language) && token.length() >= COMPOUND_MIN_LENGTH) {
      for (String term : postings.keySet()) {
        if (term.contains(token) || (term.length() >= COMPOUND_MIN_LENGTH && token.contains(term))) {
          terms.put(term, COMPOUND_FACTOR);
        }
      }
    }
    if (postings.containsKey(token)) {
      terms.put(token, 1.0);
    }
    return terms;
  }

  private List<String> tokens(String text) {
    if (text == null) {
      return List.of();
    }
    String lowerCase = text.toLowerCase(Locale.ROOT).replace("ß", "ss");
    String folded = DIACRITICS.matcher(Normalizer.normalize(lowerCase, Normalizer.Form.NFD)).replaceAll("");
    return SEPARATOR.splitAsStream(folded).filter(t -> t.length() > 1 && !STOP_WORDS.get(language).contains(t))
        .map(this::stem).toList();
  }

  private String stem(String token) {
    for (String suffix : SUFFIXES.get(language)) {
      if (token.endsWith(suffix) && token.length() - suffix.length() >= MIN_STEM_LENGTH) {
        return token.substring(0, token.length() - suffix.length());
      }
    }
    return token;
  }
}
