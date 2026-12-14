package grafioschtrader.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.BondIssuer;
import jakarta.persistence.LockModeType;

/** Public issuer directory shared by direct bonds and funds. */
public interface BondIssuerJpaRepository extends JpaRepository<BondIssuer, Integer> {

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT b FROM BondIssuer b WHERE b.idBondIssuer = ?1")
  Optional<BondIssuer> findForUpdate(Integer id);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  List<BondIssuer> findByIssuerKeyInOrderByIssuerKey(Collection<String> keys);

  List<BondIssuer> findByCompanyKeyIn(Collection<String> keys);

  /** Named query BondIssuer.ensureIssuer. Concurrent first publications share one key and preserve manual decisions. */
  @Modifying
  @Query(nativeQuery = true)
  void ensureIssuer(String key, String companyKey, Byte origin);

  /** Search by issuer or company key prefix or by part of the name. */
  @Query("SELECT b FROM BondIssuer b WHERE b.issuerKey LIKE ?1 OR b.companyKey LIKE ?1 OR UPPER(b.name) LIKE ?2 "
      + "ORDER BY b.name, b.issuerKey")
  List<BondIssuer> search(String prefix, String contains, Pageable page);

  /** Named query BondIssuer.deleteUnreferenced. Keep direct and fund references, manual groups and splits. */
  @Transactional
  @Modifying(flushAutomatically = true)
  @Query(nativeQuery = true)
  int deleteUnreferenced(byte automaticOrigin);
}
