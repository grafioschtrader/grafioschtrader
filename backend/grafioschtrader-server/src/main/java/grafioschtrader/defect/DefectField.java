package grafioschtrader.defect;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Function;

import grafioschtrader.connector.instrument.IFeedConnector.FeedSupport;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;

/**
 * The fields of an instrument that can carry a defect, with everything detection, resolution and the REST checks need
 * to know about each: the column name stored in {@code securitycurrency_defect.field}, the feed capability of a
 * connector field, its connector id, URL extension and retry counter. The product link is a security field without a
 * connector. Every other class reads this mapping instead of naming the columns itself.
 */
public enum DefectField {
  ID_CONNECTOR_HISTORY("id_connector_history", FeedSupport.FS_HISTORY, true, Securitycurrency::getIdConnectorHistory,
      Securitycurrency::getUrlHistoryExtend, Securitycurrency::getRetryHistoryLoad,
      Securitycurrency::setRetryHistoryLoad),
  ID_CONNECTOR_INTRA("id_connector_intra", FeedSupport.FS_INTRA, true, Securitycurrency::getIdConnectorIntra,
      Securitycurrency::getUrlIntraExtend, Securitycurrency::getRetryIntraLoad, Securitycurrency::setRetryIntraLoad),
  ID_CONNECTOR_DIVIDEND("id_connector_dividend", FeedSupport.FS_DIVIDEND, false,
      sc -> sc instanceof Security s ? s.getIdConnectorDividend() : null,
      sc -> sc instanceof Security s ? s.getUrlDividendExtend() : null,
      sc -> sc instanceof Security s ? s.getRetryDividendLoad() : null, (sc, retry) -> {
        if (sc instanceof Security s) {
          s.setRetryDividendLoad(retry);
        }
      }),
  ID_CONNECTOR_SPLIT("id_connector_split", FeedSupport.FS_SPLIT, false,
      sc -> sc instanceof Security s ? s.getIdConnectorSplit() : null,
      sc -> sc instanceof Security s ? s.getUrlSplitExtend() : null,
      sc -> sc instanceof Security s ? s.getRetrySplitLoad() : null, (sc, retry) -> {
        if (sc instanceof Security s) {
          s.setRetrySplitLoad(retry);
        }
      }),
  PRODUCT_LINK("product_link", null, false, sc -> sc instanceof Security s ? s.getProductLink() : null, _ -> null,
      _ -> null, (_, _) -> {
      });

  private final String column;
  private final FeedSupport feedSupport;
  private final boolean currencypairField;
  private final Function<Securitycurrency<?>, String> value;
  private final Function<Securitycurrency<?>, String> urlExtend;
  private final Function<Securitycurrency<?>, Short> retry;
  private final BiConsumer<Securitycurrency<?>, Short> retrySetter;

  DefectField(String column, FeedSupport feedSupport, boolean currencypairField,
      Function<Securitycurrency<?>, String> value, Function<Securitycurrency<?>, String> urlExtend,
      Function<Securitycurrency<?>, Short> retry, BiConsumer<Securitycurrency<?>, Short> retrySetter) {
    this.column = column;
    this.feedSupport = feedSupport;
    this.currencypairField = currencypairField;
    this.value = value;
    this.urlExtend = urlExtend;
    this.retry = retry;
    this.retrySetter = retrySetter;
  }

  /** Column name, the value stored in {@code securitycurrency_defect.field} and sent to the client. */
  public String getColumn() {
    return column;
  }

  /** Feed capability of a connector field; null for the product link. */
  public FeedSupport getFeedSupport() {
    return feedSupport;
  }

  public boolean isConnectorField() {
    return feedSupport != null;
  }

  /** Whether a currency pair has this field; dividend, split and product link exist only on a security. */
  public boolean isCurrencypairField() {
    return currencypairField;
  }

  /** The current value of the field: the connector id or the product link. */
  public String getValue(Securitycurrency<?> securitycurrency) {
    return value.apply(securitycurrency);
  }

  public String getUrlExtend(Securitycurrency<?> securitycurrency) {
    return urlExtend.apply(securitycurrency);
  }

  public Short getRetry(Securitycurrency<?> securitycurrency) {
    return retry.apply(securitycurrency);
  }

  public void resetRetry(Securitycurrency<?> securitycurrency) {
    retrySetter.accept(securitycurrency, (short) 0);
  }

  /**
   * Tells whether connector or URL extension of this field differ between the two states of an instrument. A URL
   * extension counts only while a connector is set, and an empty extension equals a missing one.
   */
  public boolean connectorChanged(Securitycurrency<?> changed, Securitycurrency<?> existing) {
    String connector = getValue(changed);
    return !Objects.equals(connector, getValue(existing))
        || connector != null && !Objects.equals(trimToNull(getUrlExtend(changed)), trimToNull(getUrlExtend(existing)));
  }

  public static Optional<DefectField> fromColumn(String column) {
    return Arrays.stream(values()).filter(f -> f.column.equals(column)).findFirst();
  }

  public static String trimToNull(String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }
}
