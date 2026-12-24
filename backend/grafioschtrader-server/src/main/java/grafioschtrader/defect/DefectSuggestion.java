package grafioschtrader.defect;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.gtnet.model.MergerGtnetDTO;
import grafioschtrader.gtnet.model.SecurityActionGtnetDTO;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    A correction for a defective public security, offered by other GTNet instances that load the same security or, for a
    security whose recorded successor has replaced it, by this installation. It repairs one defective field, or it replaces or ends the security with a security action or an earlier active until
    date. Taking it over opens the normal dialog with the suggested values; the save keeps all its checks and rights.""")
public class DefectSuggestion {

  @Schema(description = "What the suggestion repairs")
  public final DefectSuggestionKind kind;

  @Schema(description = """
      Column name of the defective field the suggestion repairs, e.g. id_connector_history; null for a security action
      and an active until date""")
  public final String field;

  @Schema(description = """
      True when this installation makes the suggestion. An empty list sourceDomains does not tell this, because it is
      also empty when a GTNet instance reported no domain.""")
  public final boolean local;

  @Schema(description = "Domains of the GTNet instances that use this value for the security")
  public final List<String> sourceDomains;

  @Schema(description = "Suggested connector id of this instance for a connector field, otherwise null")
  public final String connectorId;

  @Schema(description = "Suggested URL extension of the connector; null when the connector needs none")
  public final String urlExtension;

  @Schema(description = "Suggested product link for the field product_link, otherwise null")
  public final String productLink;

  @Schema(description = """
      The ISIN change or spin-off of the instances in sourceDomains for the kind SECURITY_ACTION; null for a merger""")
  public final SecurityActionGtnetDTO securityAction;

  @Schema(description = """
      The merger of the instances in sourceDomains for the kind SECURITY_ACTION; null for an ISIN change or spin-off""")
  public final MergerGtnetDTO merger;

  @Schema(description = "The earlier active until date for the kind ACTIVE_TO_DATE")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  public final LocalDate activeToDate;

  /**
   * A correction of one defective field: a connector when connectorId is set, otherwise a product link.
   */
  public DefectSuggestion(String field, List<String> sourceDomains, String connectorId, String urlExtension,
      String productLink) {
    this(connectorId != null ? DefectSuggestionKind.CONNECTOR : DefectSuggestionKind.PRODUCT_LINK, false, field,
        sourceDomains, connectorId, urlExtension, productLink, null, null, null);
  }

  private DefectSuggestion(DefectSuggestionKind kind, boolean local, String field, List<String> sourceDomains,
      String connectorId, String urlExtension, String productLink, SecurityActionGtnetDTO securityAction,
      MergerGtnetDTO merger, LocalDate activeToDate) {
    this.kind = kind;
    this.local = local;
    this.field = field;
    this.sourceDomains = List.copyOf(sourceDomains);
    this.connectorId = connectorId;
    this.urlExtension = urlExtension;
    this.productLink = productLink;
    this.securityAction = securityAction;
    this.merger = merger;
    this.activeToDate = activeToDate;
  }

  /**
   * A security action other instances recorded for the security.
   *
   * @param securityAction the action as the instances recorded it
   * @param sourceDomains  the domains of these instances
   * @return the suggestion
   */
  public static DefectSuggestion ofSecurityAction(SecurityActionGtnetDTO securityAction, List<String> sourceDomains) {
    return new DefectSuggestion(DefectSuggestionKind.SECURITY_ACTION, false, null, sourceDomains, null, null, null,
        securityAction, null, null);
  }

  /**
   * A merger other instances recorded for the security.
   *
   * @param merger        the merger as the instances recorded it
   * @param sourceDomains the domains of these instances
   * @return the suggestion
   */
  public static DefectSuggestion ofMerger(MergerGtnetDTO merger, List<String> sourceDomains) {
    return new DefectSuggestion(DefectSuggestionKind.SECURITY_ACTION, false, null, sourceDomains, null, null, null,
        null, merger, null);
  }

  /**
   * An earlier active until date other instances set for the security.
   *
   * @param activeToDate  the date
   * @param sourceDomains the domains of these instances
   * @return the suggestion
   */
  public static DefectSuggestion ofActiveToDate(LocalDate activeToDate, List<String> sourceDomains) {
    return new DefectSuggestion(DefectSuggestionKind.ACTIVE_TO_DATE, false, null, sourceDomains, null, null, null, null,
        null, activeToDate);
  }

  /**
   * The end of a security that a recorded security action has replaced and that nobody needs any more.
   *
   * @param activeToDate the end date
   * @return the suggestion of this installation
   */
  public static DefectSuggestion ofLocalEnd(LocalDate activeToDate) {
    return new DefectSuggestion(DefectSuggestionKind.ACTIVE_TO_DATE, true, null, List.of(), null, null, null, null,
        null, activeToDate);
  }
}
