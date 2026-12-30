package grafioschtrader.rest;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafiosch.exceptions.LimitEntityTransactionException;
import grafiosch.exceptions.ResourceNotFoundException;
import grafiosch.rest.helper.RestHelper;
import grafiosch.service.DailyLimitService;
import grafiosch.types.OperationType;
import grafioschtrader.defect.ConnectorCorrection;
import grafioschtrader.defect.ConnectorCorrection.NoPriceData;
import grafioschtrader.defect.ConnectorCorrectionResult;
import grafioschtrader.entities.BankruptSecurity;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.repository.BankruptSecurityJpaRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** Saves the corrections of many defective securities or currency pairs with one request. */
@Service
public class ConnectorCorrectionService {

  /**
   * Time after which no further correction begins. Saving one can ask several providers, and a reverse proxy usually
   * gives up a request after a minute.
   */
  private static final Duration CORRECTION_TIME = Duration.ofSeconds(15);

  private static final Logger log = LoggerFactory.getLogger(ConnectorCorrectionService.class);

  @PersistenceContext
  private EntityManager entityManager;

  private final MessageSource messageSource;
  private final BankruptSecurityJpaRepository bankruptSecurities;
  private final DailyLimitService dailyLimitService;
  private final TransactionTemplate transactionTemplate;

  public ConnectorCorrectionService(MessageSource messageSource, BankruptSecurityJpaRepository bankruptSecurities,
      DailyLimitService dailyLimitService, PlatformTransactionManager transactionManager) {
    this.messageSource = messageSource;
    this.bankruptSecurities = bankruptSecurities;
    this.dailyLimitService = dailyLimitService;
    this.transactionTemplate = new TransactionTemplate(transactionManager);
  }

  /** A save that can fail with any exception. */
  @FunctionalInterface
  interface Save {
    void run() throws Exception;
  }

  /** The normal update of one instrument, with its checks, rights and limits. */
  @FunctionalInterface
  interface Update {
    void save(ConnectorCorrection correction) throws Exception;
  }

  /**
   * Saves one correction after the other. One that cannot be saved is reported and does not stop the others.
   *
   * @param corrections the corrections in the order to save them
   * @param update      saves a single one
   * @return the results of the corrections reached in time
   * @throws Exception when the first correction fails because of the user and not of the instrument
   */
  List<ConnectorCorrectionResult> saveAll(List<ConnectorCorrection> corrections, Update update) throws Exception {
    long endNanos = System.nanoTime() + CORRECTION_TIME.toNanos();
    List<ConnectorCorrectionResult> results = new ArrayList<>();
    for (ConnectorCorrection correction : corrections) {
      if (!results.isEmpty() && System.nanoTime() - endNanos > 0) {
        break;
      }
      try {
        update.save(correction);
        results.add(new ConnectorCorrectionResult(correction.idSecuritycurrency(), null));
      } catch (SecurityException | LimitEntityTransactionException e) {
        // Concerns the user and not the instrument. The saved ones are reported first, the next request then fails.
        if (results.isEmpty()) {
          throw e;
        }
        break;
      } catch (Exception e) {
        results.add(new ConnectorCorrectionResult(correction.idSecuritycurrency(), reasonOf(e)));
      } finally {
        // Neither a failed save nor the state of the last instrument may influence the next one
        entityManager.clear();
      }
    }
    return results;
  }

  /**
   * Makes the stored instrument what a client would send: detached and with the new price connectors. Their attempts
   * start anew, also for a connector that stays the same because it delivers again.
   */
  <T extends Securitycurrency<?>> T withPriceConnectors(T stored, ConnectorCorrection correction) {
    entityManager.detach(stored);
    if (correction.history() != null) {
      stored.setIdConnectorHistory(correction.history().idConnector());
      stored.setUrlHistoryExtend(correction.history().urlExtension());
      stored.setRetryHistoryLoad((short) 0);
    }
    if (correction.intraday() != null) {
      stored.setIdConnectorIntra(correction.intraday().idConnector());
      stored.setUrlIntraExtend(correction.intraday().urlExtension());
      stored.setRetryIntraLoad((short) 0);
    }
    return stored;
  }

  /**
   * Saves the changes of a security together with its marking as without price data. An existing marking stays as it is,
   * with its note.
   *
   * @param correction the checked correction; without a marking only the save runs
   * @param save       saves the changes of the security
   * @throws Exception when one of the two fails; then nothing is saved
   */
  void saveWithMarking(ConnectorCorrection correction, Save save) throws Exception {
    NoPriceData marking = correction.noPriceData();
    if (marking == null) {
      save.run();
      return;
    }
    Exception failure = transactionTemplate.execute(status -> {
      try {
        save.run();
        mark(correction.idSecuritycurrency(), marking);
        return null;
      } catch (Exception e) {
        status.setRollbackOnly();
        return e;
      }
    });
    if (failure != null) {
      throw failure;
    }
  }

  private void mark(Integer idSecuritycurrency, NoPriceData marking) throws Exception {
    if (bankruptSecurities.findByIdSecuritycurrency(idSecuritycurrency).isPresent()) {
      return;
    }
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    String entity = BankruptSecurity.class.getSimpleName();
    dailyLimitService.check(user, entity, 1);
    bankruptSecurities.saveOnlyAttributes(
        new BankruptSecurity(idSecuritycurrency, marking.noDataSince(), marking.noTradingSince(), null), null, Set.of());
    dailyLimitService.log(user.getIdUser(), entity, OperationType.ADD, 1);
  }

  private String reasonOf(Exception e) {
    Locale locale = RestHelper.getUserLocale();
    return switch (e) {
    case DataViolationException violation -> RestHelper.createValidationError(violation, messageSource).getFieldErrors()
        .stream().map(error -> error.getField() + ": " + error.getMessage()).collect(Collectors.joining(" "));
    case GeneralNotTranslatedWithArgumentsException general -> messageSource.getMessage(general.getMessageKey(),
        general.getArguments(), locale);
    case ResourceNotFoundException notFound -> messageSource.getMessage("entity.not.found",
        new Object[] { notFound.getId() }, locale);
    default -> {
      log.warn("The defects of an instrument could not be corrected", e);
      yield ExceptionUtils.getRootCauseMessage(e);
    }
    };
  }
}
