package grafioschtrader.research;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import grafiosch.entities.User;
import grafioschtrader.types.AIRequestPurpose;
import grafioschtrader.udffill.ai.AIChatModelProvider;
import grafioschtrader.udffill.http.FakeHttpTransport;
import grafioschtrader.udffill.http.FakeHttpTransport.Answer;
import grafioschtrader.udffill.http.UDFFillHttp;

/**
 * The world outside of a research: recorded pages, a search with prepared results and a model with prepared answers.
 */
public final class ResearchTestDoubles {

  public static final String PROSHARES_2024 = "https://www.proshares.com/press-releases/proshares-announces-etf-share-splits3";
  public static final String PROSHARES_2025 = "https://www.proshares.com/press-releases/proshares-announces-etf-share-splits5";
  public static final String PROSHARES_2026 = "https://www.proshares.com/press-releases/proshares-announces-share-splits";
  public static final String TRIVAGO = "https://tss.gtb.db.com/FileView/Data.aspx?URL=10963_2023Oct31_16211422.pdf";

  /** A notice the server declares as arbitrary data. */
  public static final String MARKET_ACCESS = "https://marketaccessetf.com/Products/DownloadETFs?Filename=Market%20Access_Notice%20merging%20sub-fund_RICI%20Agriculture_30Oct2019_EN.pdf";
  public static final String XTRACKERS = "https://etf.dws.com/download/asset/b5cc8fd9-3984-4957-a7a1-f0e4bbe191f7";
  public static final String ISHARES = "https://www.ishares.com/gls-download/literature/shareholder-letters/ishares-iii-plc-shareholder-letters-en-15-sep-26.pdf";
  public static final String ASTRA_2023 = "https://nasdaqtrader.com/TraderNews.aspx?id=ECA2023-519";
  public static final String ASTRA_2024 = "https://www.nasdaqtrader.com/TraderNews.aspx?id=ECA2024-296";
  public static final String TOSHIBA = "https://www.global.toshiba/ww/ir/corporate/tender-offer.html";

  private static final Map<String, String> RECORDED = Map.of(MARKET_ACCESS,
      "defectresearch/market-access-2019-10-30.pdf", PROSHARES_2024, "securityaction/proshares-2024-10-28.html",
      PROSHARES_2025, "securityaction/proshares-2025-11-04.html", PROSHARES_2026,
      "securityaction/proshares-2026-11-03.html", TRIVAGO, "securityaction/trivago-2023-10-31.pdf", XTRACKERS,
      "defectresearch/xtrackers-2026-03-23.pdf", ISHARES, "defectresearch/ishares-2026-09-15.pdf", ASTRA_2023,
      "defectresearch/astra-2023-09-13.html", ASTRA_2024, "defectresearch/astra-2024-06-21.html", TOSHIBA,
      "defectresearch/toshiba-tender-offer.html");

  private ResearchTestDoubles() {
  }

  /** Reads the recorded pages and the given ones. */
  public static SourceReader reader(Map<String, String> pages) {
    return new SourceReader(http(uri -> {
      String recorded = RECORDED.get(uri.toString());
      if (recorded != null) {
        String contentType = MARKET_ACCESS.equals(uri.toString()) ? "application/octetstream"
            : recorded.endsWith(".pdf") ? "application/pdf" : "text/html; charset=utf-8";
        return new Answer(200, contentType, null, null, resource(recorded));
      }
      String page = pages.get(uri.toString());
      return page == null ? Answer.status(404)
          : new Answer(200, "text/html", null, null, page.getBytes(StandardCharsets.UTF_8));
    }));
  }

  public static UDFFillHttp http(Function<URI, Answer> answers) {
    return new UDFFillHttp(_ -> new InetAddress[] { InetAddress.ofLiteral("93.184.216.34") },
        new FakeHttpTransport(answers), "test");
  }

  private static byte[] resource(String name) {
    try (InputStream in = ResearchTestDoubles.class.getResourceAsStream("/" + name)) {
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Gives the results whose key occurs in the search text, and remembers the texts. */
  public static class FakeSearch implements SecurityActionWebSearch {
    public final List<String> queries = new ArrayList<>();
    private final Map<String, List<String>> urlsByTerm;

    public FakeSearch(Map<String, List<String>> urlsByTerm) {
      this.urlsByTerm = urlsByTerm;
    }

    @Override
    public boolean isConfigured() {
      return true;
    }

    @Override
    public List<Hit> search(String query) {
      queries.add(query);
      return urlsByTerm.entrySet().stream().filter(entry -> query.contains(entry.getKey()))
          .flatMap(entry -> entry.getValue().stream()).distinct().map(url -> new Hit(url, "Title", "Text")).toList();
    }
  }

  /** Answers each round with the next prepared answer, which may read line numbers from the prompt. */
  public static class FakeModels extends AIChatModelProvider {
    public final List<String> prompts = new ArrayList<>();
    private final Deque<Function<String, String>> answers;

    public FakeModels(List<Function<String, String>> answers) {
      super(null, null, null, null, "http://localhost:11434");
      this.answers = new ArrayDeque<>(answers);
    }

    @Override
    public List<AIProviderChoice> getProviders(User user, AIRequestPurpose purpose) {
      return List.of(new AIProviderChoice("openai", "test-model"));
    }

    @Override
    public AIChatResult call(Prompt prompt, User user, AIRequestPurpose purpose) {
      String text = prompt.getContents();
      prompts.add(text);
      String answer = (answers.size() == 1 ? answers.peek() : answers.poll()).apply(text);
      return new AIChatResult(new ChatResponse(List.of(new Generation(new AssistantMessage(answer)))),
          getProviders(user, purpose).getFirst());
    }
  }

  /** Counts the searches without a database. */
  public static final class FreeSearchGate extends SecurityActionSearchGate {
    public FreeSearchGate() {
      super(null, null);
    }

    @Override
    public void reserve(User user) {
      // No budget
    }
  }

  /** The number of the first line of a source in the prompt that contains a text. */
  public static int line(String prompt, String source, String text) {
    int start = prompt.indexOf("\nSOURCE " + source + " ");
    String lines = prompt.substring(start, prompt.indexOf("END OF SOURCE " + source, start));
    Matcher matcher = Pattern.compile("(?m)^(\\d+)\\| .*" + Pattern.quote(text)).matcher(lines);
    if (!matcher.find()) {
      throw new AssertionError("'" + text + "' is not in " + lines);
    }
    return Integer.parseInt(matcher.group(1));
  }
}
