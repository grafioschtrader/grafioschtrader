package grafioschtrader.research;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import grafioschtrader.research.SourceDocument.SourceLine;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.udffill.http.UDFFillHttp;
import grafioschtrader.udffill.http.UDFFillHttp.DocumentResult;
import grafioschtrader.udffill.http.UDFFillHttpException;

/** Reads a public web page or PDF document and divides its text into lines. */
@Component
public class SourceReader {

  static final int MAX_PDF_PAGES = 50;

  private static final Logger log = LoggerFactory.getLogger(SourceReader.class);

  private static final String CELL_SEPARATOR = " | ";
  private static final String WITHOUT_CONTENT = "script, style, noscript, template, svg, nav, footer, head";
  private static final Pattern WHITESPACE = Pattern.compile("(?U)[\\s\\u00A0\\u200B]+");
  private static final Pattern LINE_BREAK = Pattern.compile("\\R");

  private final UDFFillHttp http;

  public SourceReader(UDFFillHttp http) {
    this.http = http;
  }

  /**
   * Reads a source.
   *
   * @param id  the id of the source in the run
   * @param url its address
   * @return the source, empty when it cannot be read or has no text
   */
  public Optional<SourceDocument> read(String id, String url) {
    try {
      DocumentResult result = http.fetchDocument(url);
      if (!result.isSuccess()) {
        log.debug("Source {} answered status {}", url, result.status());
        return Optional.empty();
      }
      SourceDocument document = switch (result.contentType()) {
      case UDFFillHttp.CONTENT_TYPE_PDF -> pdf(id, result);
      case "text/html" -> html(id, result);
      default -> document(id, result, null, textLines(new String(result.body(), result.charset()), null));
      };
      return document.lines().isEmpty() ? Optional.empty() : Optional.of(document);
    } catch (UDFFillHttpException | IOException | RuntimeException e) {
      log.debug("Source {} cannot be read: {}", url, e.getMessage());
      return Optional.empty();
    }
  }

  /**
   * A link of a page.
   *
   * @param url  the address, always with https
   * @param text the text of the link
   */
  record Link(String url, String text) {
  }

  /**
   * Reads the links of a web page, those of its menus included.
   *
   * @param url address of the page
   * @return the links to other pages, empty when the page cannot be read or is a document
   */
  List<Link> links(String url) {
    try {
      DocumentResult result = http.fetchDocument(url);
      if (!result.isSuccess() || !"text/html".equals(result.contentType())) {
        return List.of();
      }
      return parse(result).select("a[href]").stream().map(SourceReader::link)
          .filter(link -> link.url().startsWith("https://")).distinct().toList();
    } catch (UDFFillHttpException | IOException | RuntimeException e) {
      log.debug("The links of {} cannot be read: {}", url, e.getMessage());
      return List.of();
    }
  }

  private static Link link(Element anchor) {
    // The addresses of documents often contain blanks, which a browser encodes
    anchor.attr("href", anchor.attr("href").strip().replace(" ", "%20"));
    return new Link(anchor.absUrl("href").replaceFirst("#.*$", "").replaceFirst("^http:", "https:"),
        clean(anchor.text()));
  }

  private static SourceDocument document(String id, DocumentResult result, String title, List<SourceLine> lines) {
    String host = URI.create(result.finalUrl()).getHost();
    return new SourceDocument(id, result.finalUrl(), title == null || title.isBlank() ? host : clean(title), now(),
        lines);
  }

  private static LocalDateTime now() {
    return SecurityActionHintService.now().withNano(0);
  }

  // ---- HTML

  private static SourceDocument html(String id, DocumentResult result) throws IOException {
    Document page = parse(result);
    String title = page.title();
    page.select(WITHOUT_CONTENT).remove();
    LineCollector collector = new LineCollector();
    collector.visit(page.body());
    collector.endLine();
    return document(id, result, title, collector.lines);
  }

  /** Without a charset in the header Jsoup takes the one the page declares. */
  private static Document parse(DocumentResult result) throws IOException {
    return Jsoup.parse(new ByteArrayInputStream(result.body()), result.declaredCharset(), result.finalUrl());
  }

  /** Every row of a table becomes one line, and so does the text of every other block element. */
  private static final class LineCollector {
    private final List<SourceLine> lines = new ArrayList<>();
    private final StringBuilder current = new StringBuilder();

    private void visit(Node node) {
      if (node instanceof TextNode text) {
        current.append(text.getWholeText());
      } else if (node instanceof Element element) {
        if (element.normalName().equals("tr") && element.selectFirst("table") == null) {
          endLine();
          current.append(element.children().stream().map(cell -> clean(cell.text())).filter(cell -> !cell.isEmpty())
              .collect(Collectors.joining(CELL_SEPARATOR)));
          endLine();
        } else if (element.normalName().equals("pre")) {
          endLine();
          lines.addAll(textLines(element.wholeText(), null));
        } else {
          visitChildren(element);
        }
      }
    }

    private void visitChildren(Element element) {
      if (element.normalName().equals("br")) {
        current.append(' ');
      }
      if (element.isBlock()) {
        endLine();
      }
      element.childNodes().forEach(this::visit);
      if (element.isBlock()) {
        endLine();
      }
    }

    private void endLine() {
      String text = clean(current.toString());
      current.setLength(0);
      if (!text.isEmpty()) {
        lines.add(new SourceLine(text, null));
      }
    }
  }

  // ---- PDF and plain text

  private static SourceDocument pdf(String id, DocumentResult result) throws IOException {
    try (PDDocument document = Loader.loadPDF(result.body())) {
      List<SourceLine> lines = new ArrayList<>();
      PDFTextStripper stripper = new PDFTextStripper();
      stripper.setSortByPosition(true);
      for (int page = 1; page <= Math.min(MAX_PDF_PAGES, document.getNumberOfPages()); page++) {
        stripper.setStartPage(page);
        stripper.setEndPage(page);
        lines.addAll(textLines(stripper.getText(document), page));
      }
      return document(id, result, document.getDocumentInformation().getTitle(), lines);
    }
  }

  private static List<SourceLine> textLines(String text, Integer page) {
    return LINE_BREAK.splitAsStream(text).map(SourceReader::clean).filter(line -> !line.isEmpty())
        .map(line -> new SourceLine(line, page)).toList();
  }

  private static String clean(String text) {
    return WHITESPACE.matcher(text).replaceAll(" ").strip();
  }
}
