package grafioschtrader.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import grafiosch.BaseConstants;
import grafioschtrader.types.DefectResearchDateKind;
import grafioschtrader.types.DefectResearchEvent;
import grafioschtrader.types.DefectResearchIdentification;
import grafioschtrader.types.DefectResearchOutcome;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What the researches of a security's defects have found, as stored in
 * {@code securitycurrency_defect_research.result_json}. A finding stays with its sources, model and time when a later
 * research settles nothing.
 *
 * @param version version of this format
 * @param finding the latest research with a result, null without one
 * @param unclear a later research that settled nothing, null without one
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DefectResearchResult(int version, Run finding, Run unclear) {

  public static final int CURRENT_VERSION = 1;

  @Schema(description = "One finished research of the cause of an instrument defect")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Run(
      @Schema(description = "When the research ended, UTC") @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND) LocalDateTime finishedAt,
      DefectResearchOutcome outcome, @Schema(description = "Provider and model that gave the result") String model,
      @Schema(description = "Addresses of the pages GT has read") List<String> urls,
      @Schema(description = "Events a source proves") List<Event> events,
      @Schema(description = "Events of the model that no source has proved and that were left out") int droppedEvents,
      @Schema(description = "Steps of security actions that no source has proved and that were left out") int droppedSteps,
      @Schema(description = "What the model could not clarify, plain text") String openPoints,
      @Schema(description = """
          What the model believes has happened, plain text in the language of the administrator. Nothing of it is
          checked, therefore nothing can be taken over from it. Null for a research before version 0.41.1.""") String explanation,
      @Schema(description = "Another ISIN under which a data provider lists the security, null without one") OtherListing otherListing,
      @Schema(description = "The recorded reverse split that may have replaced the ISIN, only beside otherListing") RecordedSplit reverseSplit) {

    public Run {
      urls = urls == null ? List.of() : urls;
      events = events == null ? List.of() : events;
    }
  }

  @Schema(description = "An event of the security that at least one public source proves")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Event(DefectResearchEvent event,
      @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate date, DefectResearchDateKind dateKind,
      @Schema(description = """
          Exchange as the source names it, only for a removed trading line and an instrument that is still traded.
          Whether it is the exchange of the security is for the administrator to decide.""") String line,
      @Schema(description = "Another place at which the instrument is still traded, as the source names it") String place,
      List<Evidence> evidence) {

    public Event {
      evidence = evidence == null ? List.of() : evidence;
    }
  }

  @Schema(description = """
      A public source that states an event. GT has copied the quotations from the text of the source, a language model
      has only named the lines. Whether the publisher can be trusted is for the administrator to decide.""")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Evidence(@Schema(description = "Address of the source after redirects") String url, String title,
      @Schema(description = "When GT read the source, UTC") @JsonFormat(pattern = BaseConstants.STANDARD_LOCAL_DATE_TIME_SECOND) LocalDateTime retrievedAt,
      @Schema(description = "By what the source names the security") DefectResearchIdentification identifiedBy,
      @Schema(description = "Quotation that names the security") Quotation identifiers,
      @Schema(description = "Quotation that states the date") Quotation date,
      @Schema(description = "Quotation that states the event") Quotation terms, @Schema(description = """
          The ISIN of the newer number under which the source names the security, only for NEW_NUMBER. GT has added
          country and check digit when the source states a CUSIP.""") String newIsin) {
  }

  @Schema(description = "Text of a source; the three quotations of an event may stand on different pages")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Quotation(String text, @Schema(description = "Page of a PDF document") Integer page) {
  }

  /**
   * Adds a finished research: one with a result replaces everything, an unclear one keeps the finding.
   *
   * @param known what is stored, null without a stored result
   * @param run   the finished research
   * @return the result to store
   */
  public static DefectResearchResult add(DefectResearchResult known, Run run) {
    return run.outcome() == DefectResearchOutcome.UNCLEAR
        ? new DefectResearchResult(CURRENT_VERSION, known == null ? null : known.finding(), run)
        : new DefectResearchResult(CURRENT_VERSION, run, null);
  }

  /** The research that counts: the finding, without one the unclear research. */
  public Run effective() {
    return finding == null ? unclear : finding;
  }
}
