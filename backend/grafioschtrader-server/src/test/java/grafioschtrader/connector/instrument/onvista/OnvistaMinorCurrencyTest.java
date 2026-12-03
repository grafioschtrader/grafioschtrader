package grafioschtrader.connector.instrument.onvista;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.Historyquote;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * onvista quotes a London notation in pence and names the unit in {@code isoCurrency}. Canal+ (FR001400T0D6, London
 * Stock Exchange) was stored with an opening price of 290 GBP on 2024-12-16 instead of 2.90 GBP, so every holding was
 * valued a hundred times too high.
 */
class OnvistaMinorCurrencyTest {

  private static final JsonMapper MAPPER = JsonMapper.builder()
      .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  /** First two days of the answer for STOCK/284361730/eod_history?idNotation=487242895, recorded 2026-12-02. */
  private static final String CANAL_PLUS_LSE = """
      {"entityType":"STOCK","idNotation":487242895,"isoCurrency":"GBp","unitType":"STK",
       "datetimeLast":[1734350400,1734436800],"first":[290.0,230.1],"last":[226.4,211.05],
       "high":[299.9,236.8],"low":[211.1,206.05],"volume":[70039375.0,17221107.0]}""";

  @Test
  @DisplayName("Quotes in pence (GBp) are converted to pounds")
  void penceBecomePounds() {
    List<Historyquote> quotes = read(CANAL_PLUS_LSE);

    assertThat(quotes).hasSize(2);
    Historyquote first = quotes.getFirst();
    assertThat(first.getOpen()).isCloseTo(2.90, within(1e-9));
    assertThat(first.getClose()).isCloseTo(2.264, within(1e-9));
    assertThat(first.getHigh()).isCloseTo(2.999, within(1e-9));
    assertThat(first.getLow()).isCloseTo(2.111, within(1e-9));
    assertThat(first.getVolume()).isEqualTo(70039375L);
  }

  @Test
  @DisplayName("Quotes in a major currency stay unchanged")
  void majorCurrencyUnchanged() {
    List<Historyquote> quotes = read(CANAL_PLUS_LSE.replace("\"GBp\"", "\"EUR\""));

    assertThat(quotes.getFirst().getClose()).isCloseTo(226.4, within(1e-9));
  }

  private static List<Historyquote> read(String json) {
    List<Historyquote> historyquotes = new ArrayList<>();
    OnvistaFeedConnector.addHistoryquotes(MAPPER.readValue(json, OnvistaFeedConnector.Quotes.class),
        LocalDate.of(2026, 12, 31), historyquotes);
    return historyquotes;
  }
}
