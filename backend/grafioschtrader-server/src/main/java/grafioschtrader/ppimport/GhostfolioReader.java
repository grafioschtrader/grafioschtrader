package grafioschtrader.ppimport;

import java.time.DateTimeException;
import java.util.regex.Pattern;

import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Accept only Ghostfolio JSON exports with an activities array. */
@Component
public final class GhostfolioReader implements ImportFileReader.Reader {
  private static final Pattern RELEASE = Pattern.compile("(\\d+)\\.\\d+\\.\\d+");
  private final ObjectMapper mapper;
  private final MessageSource messages;

  public GhostfolioReader(ObjectMapper mapper, MessageSource messages) {
    this.mapper = mapper;
    this.messages = messages;
  }

  @Override
  public boolean accepts(byte[] content) {
    for (byte b : content)
      if (!Character.isWhitespace(b))
        return b == '{';
    return false;
  }

  @Override
  public ImportDocument read(byte[] content, ImportContext context) {
    try {
      var root = mapper.reader().with(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .readTree(content);
      if (root != null && root.isObject() && root.path("activities").isArray()) {
        var release = GhostfolioConverter.text(root.path("meta"), "version");
        var match = RELEASE.matcher(release);
        int major = match.matches() ? Integer.parseInt(match.group(1)) : 0;
        var converter = new GhostfolioConverter(messages, major);
        return new ImportDocument(("Ghostfolio " + release).stripTrailing(), major, converter.convert(root, context));
      }
    } catch (JacksonException | DateTimeException | NumberFormatException _) {
      throw PpFileReader.invalid("unknown.format");
    }
    throw PpFileReader.invalid("unknown.format");
  }
}
