package grafioschtrader.calendar;

import java.time.LocalDate;
import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/** The days of one year on which an exchange is closed, as it published them. They are compared with the rules. */
@Schema(description = "All days of one year on which the exchange is closed, as the source lists them")
public record PublishedYear(@Schema(description = "The year, 1900 to 2100") Integer year, @Schema(description = """
    Address of the page or document with this list, http or https, at most 500 characters. GT does not open \
    it""") String sourceUrl, @Schema(description = """
    The days as yyyy-MM-dd, all of this year, at most 150. Only full closures: a day with shortened trading does not \
    belong here. Weekend days are ignored""") List<LocalDate> closures) {

  public static final int MAX_YEARS = 40;
  public static final int MAX_CLOSURES = 150;
  public static final int MAX_LENGTH_URL = 500;
}
