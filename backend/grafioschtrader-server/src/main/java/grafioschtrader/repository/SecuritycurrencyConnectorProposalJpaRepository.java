package grafioschtrader.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.SecuritycurrencyConnectorProposal;

/** Connectors found for securities with a defective price connector, at most one row per security. */
public interface SecuritycurrencyConnectorProposalJpaRepository
    extends JpaRepository<SecuritycurrencyConnectorProposal, Integer> {

  Optional<SecuritycurrencyConnectorProposal> findByIdSecuritycurrency(Integer idSecuritycurrency);

  List<SecuritycurrencyConnectorProposal> findByIdSecuritycurrencyIn(Collection<Integer> ids);

  /**
   * Deletes the rows of all other securities, whose connectors work again.
   *
   * @param ids the securities that keep their row, must not be empty
   */
  @Transactional
  @Modifying
  @Query("DELETE FROM SecuritycurrencyConnectorProposal p WHERE p.idSecuritycurrency NOT IN ?1")
  void deleteOthers(Collection<Integer> ids);
}
