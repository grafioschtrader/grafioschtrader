package grafioschtrader.sector;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.entities.BondIssuer;
import grafioschtrader.entities.FundBondHolding;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.repository.BondIssuerJpaRepository;
import grafioschtrader.repository.FundBondHoldingJpaRepository;
import grafioschtrader.sector.SectorCalculation.BondHolding;
import grafioschtrader.types.CompanyKeyOrigin;
import grafioschtrader.types.CountryKind;
import jakarta.persistence.EntityManager;

/** Resolves shared issuers under the publication or security lock. Private descriptions stay on the security. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
class BondIssuerService {
  private final BondIssuerJpaRepository issuers;
  private final FundBondHoldingJpaRepository holdings;
  private final EntityManager em;

  BondIssuerService(BondIssuerJpaRepository issuers, FundBondHoldingJpaRepository holdings, EntityManager em) {
    this.issuers = issuers;
    this.holdings = holdings;
    this.em = em;
  }

  /** An issuer belongs to the bond, independently of any manual sector classification. */
  void configure(Security security, SecuritySectorConfig config, Security before, boolean stampChanged) {
    boolean identityChanged = before == null ? stampChanged
        : !Objects.equals(before.getIsin(), security.getIsin())
            || !Objects.equals(before.getIdTenantPrivate(), security.getIdTenantPrivate());
    if (!security.isBondDirectInvestment() || identityChanged) {
      config.setIdBondIssuer(null);
      config.setPrivateBondIssuerName(null);
    }
    if (!security.isBondDirectInvestment()) {
      return;
    }
    String key = CompanyKeys.bondIssuerKey(security.getIsin(), null);
    if (key != null && config.getIdBondIssuer() == null) {
      BondIssuer issuer = resolve(List.of(key)).get(key);
      assign(security, config, issuer);
    } else if (config.getIdBondIssuer() != null && security.getIdTenantPrivate() == null
        && security.getIssuerCountry() != null) {
      issuers.findForUpdate(config.getIdBondIssuer()).ifPresent(issuer -> fillCountry(security, issuer));
    }
  }

  /** The owner can link a shared issuer but cannot publish or change one by naming a private security. */
  void choose(Security security, SecuritySectorConfig config, Integer idBondIssuer, String name) {
    String value = name == null || name.isBlank() ? null : name.strip();
    if (!security.isBondDirectInvestment() || CompanyKeys.bondIssuerKey(security.getIsin(), null) != null
        || value != null && (idBondIssuer != null || value.length() > BondIssuer.NAME_LENGTH)) {
      throw invalidIssuer();
    }
    String key = CompanyKeys.bondIssuerKey(null, value);
    if (value != null && key == null) {
      throw invalidIssuer();
    }
    config.setPrivateBondIssuerName(null);
    config.setIdBondIssuer(null);
    if (idBondIssuer != null) {
      assign(security, config, issuers.findForUpdate(idBondIssuer).orElseThrow(BondIssuerService::invalidIssuer));
    } else if (key != null) {
      if (security.getIdTenantPrivate() != null) {
        config.setPrivateBondIssuerName(value);
      } else {
        BondIssuer issuer = resolve(List.of(key)).get(key);
        if (issuer.getName() == null) {
          issuer.setName(value);
        }
        assign(security, config, issuer);
      }
    }
  }

  private static DataViolationException invalidIssuer() {
    return new DataViolationException("bond.issuer", "gt.sector.bond.issuer.invalid", null);
  }

  private static void assign(Security security, SecuritySectorConfig config, BondIssuer issuer) {
    config.setIdBondIssuer(issuer.getIdBondIssuer());
    if (security.getIdTenantPrivate() == null) {
      fillCountry(security, issuer);
    }
  }

  private static void fillCountry(Security security, BondIssuer issuer) {
    if (issuer.getCountryCode() == null) {
      issuer.setCountry(EquityIdentifiers.countryCode(security.getIssuerCountry()), CountryKind.ISSUER);
    }
  }

  /** Load existing issuers in key order, then create missing ones without overwriting a concurrent decision. */
  private Map<String, BondIssuer> resolve(Collection<String> keys) {
    Map<String, BondIssuer> result = new TreeMap<>();
    issuers.findByIssuerKeyInOrderByIssuerKey(keys).forEach(i -> result.put(i.getIssuerKey(), i));
    List<String> missing = keys.stream().filter(key -> !result.containsKey(key)).toList();
    if (!missing.isEmpty()) {
      for (String key : missing) {
        String company = CompanyKeys.bondCompanyKey(key);
        issuers.ensureIssuer(key, company, company == null ? null : CompanyKeyOrigin.CUSIP_ISSUER.getValue());
      }
      issuers.findByIssuerKeyInOrderByIssuerKey(missing).forEach(i -> result.put(i.getIssuerKey(), i));
    }
    return result;
  }

  /** Metadata can improve without changing the weights or the content hash. A proxy never supplies metadata. */
  void publish(Integer id, List<BondHolding> positions, boolean replace) {
    Map<String, BondHolding> byKey = new TreeMap<>();
    positions.forEach(p -> byKey.putIfAbsent(p.issuerKey(), p));
    Map<String, BondIssuer> resolved = byKey.isEmpty() ? Map.of() : resolve(byKey.keySet());
    byKey.forEach((key, position) -> update(resolved.get(key), position));
    if (replace) {
      replaceHoldings(id, positions, p -> resolved.get(p.issuerKey()).getIdBondIssuer());
    }
  }

  private static void update(BondIssuer issuer, BondHolding position) {
    if (position.name() != null) {
      issuer.setName(position.name());
    }
    if (position.sector() != null) {
      issuer.setSector(position.sector());
    }
    if (position.countryCode() != null && issuer.getCountryKind() != CountryKind.ISSUER) {
      issuer.setCountry(position.countryCode(), CountryKind.LOCATION_OF_RISK);
    }
  }

  /** Reconstruct the economic content for a recomputation or a copy, using keys independent of database ids. */
  List<BondHolding> positions(Integer id) {
    List<FundBondHolding> rows = holdings.findByIdSecuritycurrency(id);
    Map<Integer, BondIssuer> byId = issuers
        .findAllById(rows.stream().map(FundBondHolding::getIdBondIssuer).distinct().toList()).stream()
        .collect(Collectors.toMap(BondIssuer::getIdBondIssuer, Function.identity()));
    return rows.stream().map(row -> {
      var issuer = byId.get(row.getIdBondIssuer());
      return new BondHolding(row.getIdBondIssuer(), issuer.getIssuerKey(), row.getSleeve(), row.getWeight(),
          row.getGrossWeight(), issuer.getName(), issuer.getSector(), issuer.getCountryCode(), row.getLocalWeight(),
          row.getKnownWeight());
    }).toList();
  }

  void copy(Integer id, List<BondHolding> positions) {
    replaceHoldings(id, positions, BondHolding::idBondIssuer);
  }

  private void replaceHoldings(Integer id, List<BondHolding> positions, Function<BondHolding, Integer> issuerId) {
    var previous = holdings.findByIdSecuritycurrency(id).stream()
        .collect(Collectors.toMap(FundBondHolding::key, Function.identity()));
    for (BondHolding position : positions) {
      var key = new FundBondHolding.Key(id, issuerId.apply(position), position.sleeve().getValue());
      var row = previous.remove(key);
      if (row == null) {
        row = new FundBondHolding(key);
        em.persist(row);
      }
      row.setWeight(position.weight());
      row.setGrossWeight(position.grossWeight());
      row.setLocalWeight(position.localWeight());
      row.setKnownWeight(position.knownWeight());
    }
    previous.values().forEach(em::remove);
  }

  boolean hasHoldings(Integer id) {
    return holdings.existsByIdSecuritycurrency(id);
  }
}
