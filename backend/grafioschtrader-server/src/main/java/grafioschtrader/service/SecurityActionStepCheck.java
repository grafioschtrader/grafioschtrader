package grafioschtrader.service;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

import org.springframework.stereotype.Component;

import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.dto.SecurityActionStep.Allotment;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.validation.ISINValidator;
import grafioschtrader.validation.ValidCurrencyCodeValidator;

/**
 * Checks the values of a step that comes from outside, from a GTNet peer or from a research. A missing value is no
 * fault here, since the administrator can add it; a source that has to be complete checks that itself.
 */
@Component
public class SecurityActionStepCheck {

  private final SecurityJpaRepository securities;

  public SecurityActionStepCheck(SecurityJpaRepository securities) {
    this.securities = securities;
  }

  /**
   * Whether every value a step states can be right.
   *
   * @param step the step
   * @return false when a value is invalid, belongs to another event or names a private instrument of this instance
   */
  public boolean isPlausible(SecurityActionStep step) {
    boolean common = step.isinOld() != null && isPublic(step.isinOld(), step.currencyOld())
        && isPublic(step.isinNew(), step.currencyNew()) && isRatio(step.fromFactor(), step.toFactor())
        && isAmount(step.fractionPrice()) && isAmount(step.cashAmount());
    List<Allotment> allotments = step.allotments();
    return common && switch (step.event()) {
    case ISIN_CHANGE -> step.cashAmount() == null && allotments.isEmpty();
    case MERGER -> allotments.isEmpty();
    case SPIN_OFF -> step.isinNew() == null && step.cashAmount() == null
        && allotments.size() <= SecurityActionDatasetV1.MAX_ALLOTMENTS
        && allotments.stream().allMatch(this::isPlausible);
    case SPLIT, REVERSE_SPLIT -> step.isinNew() == null && step.cashAmount() == null && allotments.isEmpty();
    case NAME_CHANGE -> false;
    };
  }

  private boolean isPlausible(Allotment allotment) {
    Double share = allotment.costAllocation();
    return isPublic(allotment.isinNew(), allotment.currencyNew())
        && isRatio(allotment.fromFactor(), allotment.toFactor()) && (share == null || share > 0 && share < 1);
  }

  /** A ratio is stated as a whole or not at all. */
  private static boolean isRatio(Integer from, Integer to) {
    return from == null ? to == null : to != null && from > 0 && to > 0;
  }

  private static boolean isAmount(Double amount) {
    return amount == null || Double.isFinite(amount) && amount > 0;
  }

  /** Whether the stated parts of ISIN and currency are valid and do not name a private instrument. */
  private boolean isPublic(String isin, String currency) {
    return (isin == null || !isin.isBlank() && new ISINValidator().isValid(isin, null))
        && (currency == null || !currency.isBlank() && new ValidCurrencyCodeValidator().isValid(currency, null))
        && !isPrivateHere(isin, currency);
  }

  /**
   * Whether an identifier belongs to a private instrument of this instance.
   *
   * @param isin     the ISIN, null when it is unknown
   * @param currency the trading currency, null to consider every currency
   * @return true when it must not be named to others or taken over from them
   */
  public boolean isPrivateHere(String isin, String currency) {
    if (isin == null) {
      return false;
    }
    List<Security> known = currency == null ? securities.findByIsin(isin)
        : Collections.singletonList(securities.findByIsinAndCurrency(isin, currency));
    return known.stream().filter(Objects::nonNull).anyMatch(security -> security.getIdTenantPrivate() != null);
  }
}
