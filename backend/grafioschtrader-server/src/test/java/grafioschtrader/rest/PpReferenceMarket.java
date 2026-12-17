package grafioschtrader.rest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafioschtrader.dto.PpAnalysisResult;
import grafioschtrader.dto.PpImportMapping;
import grafioschtrader.dto.PpImportMapping.*;
import grafioschtrader.entities.*;
import grafioschtrader.ppimport.PpClientData;
import grafioschtrader.ppimport.PpClientData.Instrument;
import grafioschtrader.ppimport.PpFileReader;
import grafioschtrader.ppimport.PpModelConverter;
import grafioschtrader.repository.*;
import grafioschtrader.types.*;

/** Short-lived, tenant-private listings for an unchanged PP export. No connector or existing listing is edited. */
final class PpReferenceMarket implements AutoCloseable {
  private final SecurityJpaRepository securities;
  private final HistoryquoteJpaRepository quotes;
  private final SecuritysplitJpaRepository splits;
  private final TradingDaysPlusJpaRepository calendar;
  private final CurrencypairJpaRepository pairs;
  private final TransactionTemplate transaction;
  private final List<LocalDate> addedDays = new ArrayList<>();
  private final List<Integer> addedPairs = new ArrayList<>();
  private final Map<String, Integer> listings = new LinkedHashMap<>();
  private final PpClientData data;
  private final Map<AssetclassType, Assetclass> assets = new EnumMap<>(AssetclassType.class);

  /**
   * Read the same bytes that will be posted through REST. No database changes until the resource is in a try block.
   *
   * @param context test context
   * @param file    unchanged PP export
   * @throws IOException if the fixture cannot be read
   */
  PpReferenceMarket(ApplicationContext context, ClassPathResource file) throws IOException {
    securities = context.getBean(SecurityJpaRepository.class);
    quotes = context.getBean(HistoryquoteJpaRepository.class);
    splits = context.getBean(SecuritysplitJpaRepository.class);
    calendar = context.getBean(TradingDaysPlusJpaRepository.class);
    pairs = context.getBean(CurrencypairJpaRepository.class);
    transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    var client = new PpFileReader().read(file.getContentAsByteArray(), null).client();
    data = PpModelConverter.convert(client);
    for (var asset : context.getBean(AssetclassJpaRepository.class).findAll()) {
      if (asset.getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.DIRECT_INVESTMENT) {
        assets.putIfAbsent(asset.getCategoryType(), asset);
      }
    }
  }

  /**
   * Give each booked instrument a manual listing. Index-only watch entries are deliberately omitted.
   *
   * @param tenant   owner of the imported portfolios
   * @param weekends exceptional dates in the original demo
   */
  void prepare(int tenant, List<LocalDate> weekends) {
    for (var day : weekends) {
      assertThat(calendar.existsById(day)).as("standard calendar %s", day).isFalse();
      calendar.saveAndFlush(new TradingDaysPlus(day));
      addedDays.add(day);
    }
    var exchange = securities.findByIsinAndCurrency("AT0000652011", "EUR").getStockexchange();
    var booked = data.bookings().stream().map(b -> b.instrument()).collect(Collectors.toSet());
    for (var source : data.instruments()) {
      if (!booked.contains(source.id())) {
        continue;
      }
      var security = listing(source, tenant, exchange);
      var id = securities.saveAndFlush(security).getId();
      listings.put(source.id(), id);
      if ("US0231351067".equals(source.isin())) {
        split(id, LocalDate.of(2022, 6, 6), 20);
        price(id, LocalDate.of(2022, 4, 27), 133.80);
      } else if (source.name().equals("Original") || source.name().equals("Adjusted")) {
        split(id, LocalDate.of(2024, 1, 19), 2);
        // Leave the 9th missing on Original. On Adjusted the existing value must win over the file's 50.
        boolean original = source.name().equals("Original");
        price(id, LocalDate.of(2024, 1, original ? 8 : 9), original ? 50 : 49);
      }
    }
    pair("EUR", "GBP", 0.86);
    pair("GBP", "EUR", 1 / 0.86);
    pair("USD", "EUR", 0.90);
  }

  private void pair(String from, String to, double close) {
    if (pairs.findByFromCurrencyAndToCurrency(from, to) == null) {
      var pair = new Currencypair(from, to);
      pair.setSLast(close);
      pair.setSTimestamp(LocalDate.of(2024, 1, 9).atStartOfDay());
      var id = pairs.saveAndFlush(pair).getId();
      addedPairs.add(id);
      price(id, LocalDate.of(2024, 1, 9), close);
    }
  }

  /**
   * Create a manual stock in the price test's rollback transaction.
   *
   * @param tenant owner of the stock
   * @return newly persisted test listing
   */
  Security manualStock(int tenant) {
    var exchange = securities.findByIsinAndCurrency("AT0000652011", "EUR").getStockexchange();
    return securities.saveAndFlush(listing(data.instruments().getFirst(), tenant, exchange));
  }

  private Security listing(Instrument source, int tenant, Stockexchange exchange) {
    boolean bond = source.name().equals("Bond");
    var stock = new Security();
    stock.setName("PP test " + source.name());
    stock.setCurrency(source.currency());
    stock.setStockexchange(exchange);
    stock.setAssetClass(assets.get(bond ? AssetclassType.FIXED_INCOME : AssetclassType.EQUITIES));
    stock.setIdTenantPrivate(tenant);
    stock.setDistributionFrequency(DistributionFrequency.DF_AD_HOC);
    stock.setActiveFromDate(LocalDate.of(2010, 1, 1));
    stock.setActiveToDate(LocalDate.of(2036, 1, 1));
    stock.setLeverageFactor(1);
    if (bond) {
      stock.setDenomination(100);
    }
    return stock;
  }

  private void price(int id, LocalDate day, double close) {
    quotes.saveAndFlush(new Historyquote(id, HistoryquoteCreateType.MANUAL_IMPORTED, day, close));
  }

  private void split(int id, LocalDate day, int factor) {
    var split = new Securitysplit(id, day, 1, factor, CreateType.ADD_MODIFIED_USER);
    split.setCreateModifyTime(day.atStartOfDay());
    splits.saveAndFlush(split);
  }

  /** @return explicit PP UUID to GT listing selections, including Bitcoin */
  Map<String, Integer> selections() {
    return Map.copyOf(listings);
  }

  /** @return source snapshot for checking persisted data against the exported transactions */
  PpClientData source() {
    return data;
  }

  /**
   * Use the original components and assert that the observed price evidence agrees with the desktop export.
   *
   * @param analysis response after selecting the private listings
   * @return editor choices for the rehearsal and both commits
   */
  PpImportMapping mapping(PpAnalysisResult analysis) {
    assertThat(analysis.findings()).filteredOn(PpAnalysisResult.Finding::error).isEmpty();
    var groups = analysis.portfolios().stream()
        .map(p -> new Group(p.accounts().stream().map(PpAnalysisResult.AccountRow::uuid).sorted().toList(), p.name(),
            "EUR", CostBasisMethod.FIFO, null))
        .toList();
    int plan = Integer.parseInt(analysis.options().plans().getFirst().key);
    var depots = data.depots().stream().map(d -> new DepotChoice(d.id(), plan, d.reference(), List.of())).toList();
    var choices = new ArrayList<Selection>();
    for (var match : analysis.securities()) {
      if (match.watchOnly()) {
        assertThat(listings).doesNotContainKey(match.uuid());
        continue;
      }
      var basis = switch (match.name()) {
      case "Original" -> PpSplitBasis.ORIGINAL;
      case "Adjusted", "Amazon.com Inc." -> PpSplitBasis.ADJUSTED;
      default -> null;
      };
      assertThat(match.split().proposal()).as(match.name()).isEqualTo(basis);
      assertThat(match.bond()).isEqualTo("Bond".equals(match.name()));
      choices.add(new Selection(match.uuid(), listings.get(match.uuid()), basis,
          match.bond() ? PpBondDenomination.NOMINAL : null));
    }
    assertThat(choices).hasSize(listings.size());
    return new PpImportMapping(groups, depots, choices);
  }

  /** Restore the global calendar even if test-owned market data cannot be removed. */
  @Override
  public void close() {
    calendar.deleteAllById(addedDays);
    transaction.executeWithoutResult(_ -> {
      for (int id : listings.values()) {
        quotes.deleteByIdSecuritycurrency(id);
        splits.deleteByIdSecuritycurrency(id);
        // Flush before Hibernate tries to disassociate the non-null foreign key of remaining quotes.
        quotes.flush();
        securities.deleteById(id);
      }
      for (int id : addedPairs) {
        quotes.deleteByIdSecuritycurrency(id);
        quotes.flush();
        pairs.deleteById(id);
      }
    });
  }
}
