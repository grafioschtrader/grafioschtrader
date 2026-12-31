package grafioschtrader.connector.instrument.generic;

import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import grafiosch.common.UiLanguages;
import grafiosch.rest.helper.RestHelper;

/** Writes the reason of a refused definition in the language of the current user. */
@Component
public class ConnectorDraftMessages {

  private final MessageSource messageSource;

  public ConnectorDraftMessages(MessageSource messageSource) {
    this.messageSource = messageSource;
  }

  /**
   * The reason with the field it concerns.
   *
   * @param problem the refusal, null for none
   * @return the text, null without a refusal
   */
  public String text(ConnectorDraftException problem) {
    if (problem == null) {
      return null;
    }
    String message = messageSource.getMessage(problem.getMessageKey(), problem.getMessageArgs(),
        RestHelper.getUserLocale());
    return problem.getPath() == null || "shortId".equals(problem.getPath()) ? message
        : problem.getPath() + ": " + message;
  }

  /** Proposes a description in every language of the user interface, because descriptions are not exchanged. */
  public Map<String, String> description(ConnectorDefinitionExchange.Content content) {
    Object[] host = { URI.create(content.draft().domainUrl()).getHost() };
    return UiLanguages.codes().stream().collect(Collectors.toMap(language -> language, language -> messageSource
        .getMessage("gt.connector.gtnet.description", host, Locale.forLanguageTag(language))));
  }
}
