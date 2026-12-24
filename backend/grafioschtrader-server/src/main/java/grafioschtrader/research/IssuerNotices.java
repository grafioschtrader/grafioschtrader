package grafioschtrader.research;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import grafioschtrader.research.SecurityActionWebSearch.Hit;
import grafioschtrader.research.SourceReader.Link;

/**
 * Looks on the website of an issuer for its notices about a security. Issuers keep them for years, but a search engine
 * hardly finds them, because they often state neither ISIN nor ticker. Only pages of this website are read: the one of
 * the product, the start page and, when neither links to a notice, one page with documents.
 */
public final class IssuerNotices {

  static final int MAX_NOTICES = 2;

  private static final String DESCRIPTION = "Document on the website of the issuer";

  private static final Pattern NOTICE = Pattern.compile("(?iu)merg(?:er|ing)|fusion|verschmelz|liquidat|clos(?:ure|ed)"
      + "|terminat|dissol|aufl\u00f6s|schlie(?:ss|\u00df)ung|delist|dekotier|notice|shareholder|announcement|avis|mitteilung"
      + "|ank\u00fcndigung|anleger|aktion\u00e4r");
  private static final Pattern DOCUMENTS = Pattern
      .compile("(?iu)document|dokument|notice|announcement|mitteilung|literature|publication|publikation|unterlagen");

  private IssuerNotices() {
  }

  /**
   * Finds the notices.
   *
   * @param reader      reads the pages
   * @param productLink link to the product of the issuer, may be null; one that no longer works still names the website
   * @param name        name of the security
   * @param lastPrice   day of its last price, null when unknown; notices of this time come first
   * @return at most {@link #MAX_NOTICES} documents
   */
  public static List<Hit> find(SourceReader reader, String productLink, String name, LocalDate lastPrice) {
    URI product = website(productLink).orElse(null);
    if (product == null) {
      return List.of();
    }
    Map<String, Link> links = new LinkedHashMap<>();
    Set<String> pages = new HashSet<>();
    for (String page : List.of(product.toString(), "https://" + product.getHost() + "/")) {
      collect(reader, page, product, pages, links);
    }
    if (notices(links, name).isEmpty()) {
      links.values().stream().filter(link -> DOCUMENTS.matcher(link.text()).find()).findFirst()
          .ifPresent(link -> collect(reader, link.url(), product, pages, links));
    }
    return notices(links, name).stream().sorted(Comparator.comparing(link -> !isOfTime(link, lastPrice)))
        .limit(MAX_NOTICES).map(link -> new Hit(link.url(), link.text(), DESCRIPTION)).toList();
  }

  /** The address of the product with https, the only scheme that is read. */
  private static Optional<URI> website(String productLink) {
    try {
      URI uri = URI.create(String.valueOf(productLink).strip().replaceFirst("(?i)^http:", "https:"));
      return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null ? Optional.of(uri) : Optional.empty();
    } catch (IllegalArgumentException _) {
      return Optional.empty();
    }
  }

  private static void collect(SourceReader reader, String page, URI product, Set<String> pages,
      Map<String, Link> links) {
    if (pages.add(page)) {
      reader.links(page).stream().filter(link -> isSameWebsite(link.url(), product)).forEach(link -> links
          .merge(link.url(), link, (known, other) -> known.text().length() >= other.text().length() ? known : other));
    }
  }

  private static boolean isSameWebsite(String url, URI product) {
    return website(url).filter(uri -> domain(uri).equals(domain(product))).isPresent();
  }

  private static String domain(URI uri) {
    return uri.getHost().toLowerCase(Locale.ROOT).replaceFirst("^www\\.", "");
  }

  private static List<Link> notices(Map<String, Link> links, String name) {
    return new ArrayList<>(links.values()).stream().filter(link -> {
      String text = described(link);
      return NOTICE.matcher(text).find() && SecurityNames.isNamedIn(text, name);
    }).toList();
  }

  private static boolean isOfTime(Link link, LocalDate lastPrice) {
    return lastPrice != null && described(link).contains(String.valueOf(lastPrice.getYear()));
  }

  /** Text and address of a link; the name of the file often says more than the text. */
  private static String described(Link link) {
    String url = link.url();
    try {
      url = URLDecoder.decode(url, StandardCharsets.UTF_8);
    } catch (IllegalArgumentException _) {
      // The address is searched as it is
    }
    return link.text() + " " + url.replace('_', ' ');
  }
}
