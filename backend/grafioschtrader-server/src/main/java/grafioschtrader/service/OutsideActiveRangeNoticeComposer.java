package grafioschtrader.service;

import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.List;
import java.util.Locale;

import org.springframework.context.MessageSource;

import grafiosch.BaseConstants;
import grafioschtrader.dto.OutsideActiveRangeDetail;
import grafioschtrader.entities.Security;
import grafioschtrader.types.ActiveRangeDeviationKind;

/**
 * Composes the fixed text of the notice that tells a client which of its transactions lie outside the active range of a
 * security and which of its positions stay open after the end, in the language of the recipient.
 *
 * <p>
 * Every value is formatted here for the locale of the recipient and inserted into the message as a finished string, so
 * no {@code MessageFormat} number or date pattern is involved. Each part appears only when it applies: the security,
 * the transactions outside the range with what happens next, the open positions with the request to book the redemption
 * or sale, the consequence for the period performance and the note of the administrator.
 * </p>
 */
public class OutsideActiveRangeNoticeComposer {

  private static final String PREFIX = "gt.outside.active.range.notice.";
  private static final String NO_VALUE = "-";
  private static final int MAX_FRACTION_DIGITS = 8;

  private final MessageSource messageSource;

  public OutsideActiveRangeNoticeComposer(MessageSource messageSource) {
    this.messageSource = messageSource;
  }

  /**
   * Subject line of the notice.
   *
   * @param security the security concerned
   * @param locale   the language of the recipient
   * @return the translated subject naming the security
   */
  public String subject(Security security, Locale locale) {
    return messageSource.getMessage(PREFIX + "subject", new Object[] { security.getName() }, locale);
  }

  /**
   * Text of the notice for one client.
   *
   * @param security the security concerned, with its active range
   * @param rows     the transactions outside the range and the open positions after the end of this one client
   * @param locale   the language of the recipient
   * @param note     optional note of the administrator; blank or null leaves out the heading as well
   * @return the paragraphs of the notice separated by an empty line
   */
  public String body(Security security, List<OutsideActiveRangeDetail> rows, Locale locale, String note) {
    final DateTimeFormatter dateFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale);
    final NumberFormat numberFormat = NumberFormat.getNumberInstance(locale);
    numberFormat.setMaximumFractionDigits(MAX_FRACTION_DIGITS);
    final StringBuilder sb = new StringBuilder();

    sb.append(msg("security", locale, security.getName(), orNoValue(security.getIsin()), security.getCurrency(),
        date(security.getActiveFromDate(), dateFormatter), date(security.getActiveToDate(), dateFormatter)));

    List<OutsideActiveRangeDetail> transactions = rows.stream()
        .filter(row -> row.kind != ActiveRangeDeviationKind.OPEN_AFTER_END).toList();
    if (!transactions.isEmpty()) {
      paragraph(sb).append(msg("transactions", locale));
      transactions.forEach(row -> line(sb)
          .append(msg("transaction.line", locale, date(row.date, dateFormatter), transactionType(row, locale),
              numberFormat.format(row.units), row.quotation == null ? NO_VALUE : numberFormat.format(row.quotation),
              orNoValue(row.portfolioName), orNoValue(row.securityaccountName))));
      line(sb).append(msg("transactions.remedy", locale));
    }

    List<OutsideActiveRangeDetail> openPositions = rows.stream()
        .filter(row -> row.kind == ActiveRangeDeviationKind.OPEN_AFTER_END).toList();
    if (!openPositions.isEmpty()) {
      paragraph(sb).append(msg("open", locale, date(security.getActiveToDate(), dateFormatter)));
      openPositions.forEach(row -> line(sb).append(msg("open.line", locale, numberFormat.format(row.units),
          orNoValue(row.portfolioName), orNoValue(row.securityaccountName))));
      line(sb).append(msg("open.remedy", locale));
    }

    paragraph(sb).append(msg("consequence", locale));
    if (note != null && !note.isBlank()) {
      paragraph(sb).append(msg("note", locale));
      line(sb).append(note.strip());
    }
    return sb.toString();
  }

  private String transactionType(OutsideActiveRangeDetail row, Locale locale) {
    return row.transactionType == null ? NO_VALUE
        : messageSource.getMessage(row.transactionType.name(), null, row.transactionType.name(), locale);
  }

  private String msg(String key, Locale locale, Object... args) {
    return messageSource.getMessage(PREFIX + key, args.length == 0 ? null : args, locale);
  }

  private static String date(LocalDate date, DateTimeFormatter dateFormatter) {
    return date == null ? NO_VALUE : dateFormatter.format(date);
  }

  private static String orNoValue(String value) {
    return value == null || value.isBlank() ? NO_VALUE : value;
  }

  private static StringBuilder line(StringBuilder sb) {
    return sb.append(BaseConstants.NEW_LINE);
  }

  private static StringBuilder paragraph(StringBuilder sb) {
    return sb.append(BaseConstants.NEW_LINE).append(BaseConstants.NEW_LINE);
  }
}
