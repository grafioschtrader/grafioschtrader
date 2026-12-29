package grafioschtrader.platformimport.csv;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import grafioschtrader.platformimport.csv.CsvRecords.CsvRecord;

class CsvRecordsTest {

  @Test
  void quotedFieldsKeepSeparatorsQuotesAndLineBreaks() {
    assertThat(CsvRecords.parse("a,\"-1.234,56\",\"say \"\"x\"\"\"\r\nb,\"two\r\nlines\",c\r\n\r\nd,e,f", ',', false))
        .containsExactly(new CsvRecord(1, List.of("a", "-1.234,56", "say \"x\"")),
            new CsvRecord(2, List.of("b", "two\nlines", "c")), new CsvRecord(5, List.of("d", "e", "f")));
  }

  @Test
  void trailingEmptyFieldIsDroppedOnlyOnRequest() {
    assertThat(CsvRecords.parse("a,b,\n,,\n", ',', false)).extracting(CsvRecord::fields)
        .containsExactly(List.of("a", "b", ""), List.of("", "", ""));
    assertThat(CsvRecords.parse("a,b,\n", ',', true)).extracting(CsvRecord::fields).containsExactly(List.of("a", "b"));
  }
}
