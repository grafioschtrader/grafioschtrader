package grafioschtrader.dto;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import grafioschtrader.types.SecurityActionType;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Security actions that concern the current tenant, are not applied and depend on each other or share the old security.
 * They are applied one after the other, because the units of a step follow from the step before.
 *
 * @param steps the open actions by date; only the first one can be previewed
 */
@Schema(description = "Open security actions of the current tenant that belong together, in the order to apply them")
public record PendingSecurityActionChainDto(List<Step> steps) {

  /** What keeps a step from being applied; the names are the keys of the texts, which say what to do. */
  public enum Obstacle {
    /** The price history of the parent of a spin-off is being loaded again. */
    SECURITY_ACTION_OBSTACLE_HISTORY_RELOADING,
    /** An administrator has to determine the price basis of a later spin-off. */
    SECURITY_ACTION_OBSTACLE_HISTORY_BASIS
  }

  /**
   * One open action.
   *
   * @param successors name and ISIN of the successor or of the targets, empty for a merger paid only in cash
   * @param obstacle   what keeps the step from being applied now, null when nothing is known
   */
  public record Step(Integer idSecurityAction, SecurityActionType actionType,
      @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate actionDate, String nameOld, String isinOld,
      List<String> successors, Obstacle obstacle) {
  }
}
