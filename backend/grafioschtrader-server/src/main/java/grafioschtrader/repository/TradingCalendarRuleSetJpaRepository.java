package grafioschtrader.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import grafiosch.rest.UpdateCreateJpaRepository;
import grafioschtrader.entities.TradingCalendarRuleSet;
import jakarta.persistence.LockModeType;

/**
 * Repository for the trading calendar rule sets, the shared data from which the closures of a stock exchange can be
 * calculated instead of deriving them from the quotes of a reference index.
 */
public interface TradingCalendarRuleSetJpaRepository extends JpaRepository<TradingCalendarRuleSet, Integer>,
    TradingCalendarRuleSetJpaRepositoryCustom, UpdateCreateJpaRepository<TradingCalendarRuleSet> {

  List<TradingCalendarRuleSet> findAllByOrderByNameAsc();

  /**
   * Finds the rule set written for a market identifier code. Used when a stock exchange is created with that MIC, so
   * the matching rule set can be assigned without the user having to look it up.
   *
   * @param mic the market identifier code
   * @return the rule set carrying this MIC, or empty when none does
   */
  Optional<TradingCalendarRuleSet> findByMic(String mic);

  Optional<TradingCalendarRuleSet> findByName(String name);

  /**
   * Returns which rule set extends which one, without loading the rule sets.
   *
   * @return one row per rule set that extends another one
   */
  @Query("""
      SELECT r.idTradingCalendarRuleSet AS id, r.idExtendsRuleSet AS idExtends FROM TradingCalendarRuleSet r
      WHERE r.idExtendsRuleSet IS NOT NULL""")
  List<IdExtends> findInheritance();

  /**
   * Loads rule sets and locks them until the end of the transaction. Everybody who locks the changed set together with
   * all sets it will extend cannot create a cycle with somebody who does the same at that moment.
   *
   * @param ids the rule sets, which are locked in ascending order so that two callers cannot block each other
   * @return the rule sets that exist
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT r FROM TradingCalendarRuleSet r WHERE r.idTradingCalendarRuleSet IN ?1 ORDER BY r.idTradingCalendarRuleSet")
  List<TradingCalendarRuleSet> findAllByIdAndLock(Collection<Integer> ids);

  /**
   * Counts the stock exchanges that currently calculate their trading calendar from the given rule set. A rule set that
   * is still in use must not be deleted.
   *
   * Named query: TradingCalendarRuleSet.countUsingStockexchanges
   *
   * @param idTradingCalendarRuleSet the rule set to check
   * @return number of referencing stock exchanges, never null
   */
  @Query(nativeQuery = true)
  int countUsingStockexchanges(Integer idTradingCalendarRuleSet);

  /**
   * Returns the number of referencing stock exchanges for every rule set, so the overview table can show at a glance
   * which rule sets are in use. Rule sets without a single exchange are absent from the result.
   *
   * Named query: TradingCalendarRuleSet.countUsingStockexchangesGrouped
   *
   * @return rows of rule set id and usage count
   */
  @Query(nativeQuery = true)
  List<IdRuleSetUsage> countUsingStockexchangesGrouped();

  /** Projection of a rule set and the one it extends. */
  public static interface IdExtends {
    Integer getId();

    Integer getIdExtends();
  }

  /** Projection of the per rule set usage count. */
  public static interface IdRuleSetUsage {
    Integer getIdTradingCalendarRuleSet();

    Integer getUsedByExchanges();
  }
}
