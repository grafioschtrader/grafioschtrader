package grafioschtrader.research;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Which names of funds count as the same one. A fund of the same issuer that differs in a single word must not.
 */
class SecurityNamesTest {

  @ParameterizedTest(name = "{0} | {1}: {2}")
  @CsvSource(delimiter = '|', textBlock = """
      RBS Market Access RICI-Agriculture Index ETF (USD) | of the Market Access RICI Agriculture Index UCITS ETF (the "Fund") | true
      RBS Market Access RICI-Agriculture Index ETF (USD) | of the Market Access RICI Metals Index UCITS ETF         | false
      RBS Market Access RICI-Agriculture Index ETF (USD) | the Market Access RICI Agriculture Enhanced UCITS ETF    | false
      RBS Market Access RICI-Agriculture Index ETF (USD) | the Market Access Rogers International Commodity Index UCITS ETF | false
      iShares Global Aggregate Bond ETF                  | Vanguard Global Aggregate Bond UCITS ETF                 | false
      iShares Global Aggregate Bond ETF                  | iShares Global Aggregate Bond UCITS ETF USD (Acc)        | true
      iShares Global Aggregate Bond ETF                  | iShares Global Aggregate Bond ESG UCITS ETF              | false
      iShares Global Aggregate Bond ETF                  | iShares Global Aggregate Bond UCITS ETF EUR Hedged       | false
      iShares Global Aggregate Bond ETF USD (Dist)       | iShares Global Aggregate Bond UCITS ETF EUR (Dist)       | false
      iShares Global Aggregate Bond ETF USD (Dist)       | iShares Global Aggregate Bond UCITS ETF USD (Acc)        | false
      Xtrackers MSCI Europe UCITS ETF                    | Xtrackers MSCI Europe Value UCITS ETF                    | false
      Xtrackers MSCI Europe UCITS ETF                    | Amundi MSCI Europe UCITS ETF                             | false
      OSRAM Licht AG                                     | OSRAM-Licht                                              | false
      """)
  @DisplayName("Another spelling counts, another fund does not")
  void find(String name, String text, boolean found) {
    assertThat(SecurityNames.find(text, name).isPresent()).isEqualTo(found);
  }
}
