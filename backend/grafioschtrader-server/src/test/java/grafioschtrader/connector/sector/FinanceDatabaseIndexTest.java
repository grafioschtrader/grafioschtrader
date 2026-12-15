package grafioschtrader.connector.sector;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Rows taken from the FinanceDatabase equity files of revision 98873b7e (December 2026), reduced to the columns the
 * index reads.
 */
class FinanceDatabaseIndexTest {

  private static final String HEADER = "symbol,name,sector,mic,country,isin,delisted\n";

  @TempDir
  Path directory;

  @Test
  @DisplayName("A delisted row of another company does not make a listed equity ambiguous")
  void delistedRowYieldsToListedRows() throws IOException {
    FinanceDatabaseIndex index = index("BER.csv", """
        4S0.BE,NOW Inc.,Energy,XBER,United States,US81762P1021,True
        QIT1.BE,CIT Group Inc.,Financials,XBER,United States,US1729081059,True
        CIT.BE,Cintas Corp.,Industrials,XBER,United States,US1729081059,False
        """, "NYQ.csv", """
        NOW,"ServiceNow, Inc.",Information Technology,XNYS,United States,US81762P1021,False
        """);

    FinanceDatabaseIndex.Match serviceNow = index.match(key("US81762P1021"));
    assertThat(serviceNow.ambiguous()).isFalse();
    assertThat(serviceNow.sector()).isEqualTo("Information Technology");
    FinanceDatabaseIndex.Match cintas = index.match(key("US1729081059"));
    assertThat(cintas.ambiguous()).isFalse();
    assertThat(cintas.sector()).isEqualTo("Industrials");
  }

  @Test
  @DisplayName("Listed rows that disagree on the sector stay ambiguous")
  void listedRowsInConflictStayAmbiguous() throws IOException {
    FinanceDatabaseIndex index = index("IOB.csv", """
        0A3T.IL,SEA LTD SEA ADS REPRESENTING OR,Information Technology,XLON,Singapore,US81141R1005,False
        """, "NYQ.csv", """
        SE,Sea Limited,Communication Services,XNYS,Singapore,US81141R1005,False
        """);

    assertThat(index.match(key("US81141R1005")).ambiguous()).isTrue();
  }

  @Test
  @DisplayName("Delisted rows still classify an equity that has no listed row")
  void delistedRowsAloneStillCount() throws IOException {
    FinanceDatabaseIndex index = index("MCX.csv", """
        YNDX.ME,Yandex N.V.,Communication Services,MISX,Netherlands,NL0009805522,True
        """, "FRA.csv", """
        YDX.F,Yandex N.V.,Communication Services,XFRA,Netherlands,NL0009805522,True
        """);

    FinanceDatabaseIndex.Match yandex = index.match(key("NL0009805522"));
    assertThat(yandex.ambiguous()).isFalse();
    assertThat(yandex.sector()).isEqualTo("Communication Services");
  }

  private FinanceDatabaseIndex index(String firstFile, String firstRows, String secondFile, String secondRows)
      throws IOException {
    FinanceDatabaseIndex index = new FinanceDatabaseIndex();
    index.read(Files.writeString(directory.resolve(firstFile), HEADER + firstRows));
    index.read(Files.writeString(directory.resolve(secondFile), HEADER + secondRows));
    return index;
  }

  private static EquityIssueKey key(String isin) {
    return new EquityIssueKey(isin, List.of(), null);
  }
}
