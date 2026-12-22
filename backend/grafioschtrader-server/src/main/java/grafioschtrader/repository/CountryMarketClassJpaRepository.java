package grafioschtrader.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import grafioschtrader.entities.CountryMarketClass;

/** Installation-wide market classes used by the country report and sector administration. */
public interface CountryMarketClassJpaRepository extends JpaRepository<CountryMarketClass, String> {
  /**
   * CountryMarketClass.overview combines configured and observed countries. Aggregate bonds and equities separately so
   * multiple issues never multiply a country's gross fund weights. Unclassified countries come first, then the largest
   * weights within each group.
   *
   * @return country code, nullable class byte, gross bond weight, distinct bond issuers and equity issues
   */
  @Query(nativeQuery = true)
  List<Object[]> overview();
}
