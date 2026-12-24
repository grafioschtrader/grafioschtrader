package grafioschtrader.repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import grafioschtrader.entities.SecurityActionHint;
import jakarta.persistence.LockModeType;

/** The cases of missing security actions, at most one per instrument. */
public interface SecurityActionHintJpaRepository extends JpaRepository<SecurityActionHint, Integer> {

  /**
   * Reads the case of an instrument for a change. The caller has locked the instrument before, so that all paths take
   * the two locks in the same order.
   *
   * @param idSecuritycurrency the instrument
   * @return its case, empty when it has none
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT h FROM SecurityActionHint h WHERE h.idSecuritycurrency = ?1")
  Optional<SecurityActionHint> findForUpdate(Integer idSecuritycurrency);

  /** Whether an instrument has a case, without loading it, so that a later lock reads its latest state. */
  boolean existsByIdSecuritycurrency(Integer idSecuritycurrency);

  /** The instrument of a case, without loading the case for the same reason. */
  @Query("SELECT h.idSecuritycurrency FROM SecurityActionHint h WHERE h.idSecurityActionHint = ?1")
  Optional<Integer> findIdSecuritycurrency(Integer idSecurityActionHint);

  List<SecurityActionHint> findByIdSecuritycurrencyIn(Collection<Integer> idSecuritycurrencies);

  Page<SecurityActionHint> findByStateIn(Collection<Byte> states, Pageable pageable);

  Page<SecurityActionHint> findByStateInAndIdSecuritycurrency(Collection<Byte> states, Integer idSecuritycurrency,
      Pageable pageable);

  long countByStateIn(Collection<Byte> states);

  /**
   * Named query SecurityActionHint.findPeerCheckIds. The instruments about which the weekly task asks the GTNet peers:
   * public and active ones with an ISIN that occur in a watchlist or a transaction, and those with an unsettled case.
   *
   * @param today reference date of the run; an instrument that ended before it is left out unless it has a case
   * @return the ids of the instruments, ascending
   */
  @Query(nativeQuery = true)
  List<Integer> findPeerCheckIds(LocalDate today);
}
