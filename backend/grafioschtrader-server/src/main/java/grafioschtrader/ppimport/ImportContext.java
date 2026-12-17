package grafioschtrader.ppimport;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import grafiosch.common.ClientClock;
import grafiosch.entities.User;
import grafioschtrader.service.GlobalparametersService;

/** Capture the caller's calendar, language and permitted currencies before parsing. */
public record ImportContext(ZoneId zone, boolean zoneGiven, LocalDate today, Set<String> currencies, Locale locale) {
  public static ImportContext current(User user, GlobalparametersService parameters) {
    return new ImportContext(ClientClock.zone(), ClientClock.hasZone(), ClientClock.today(),
        parameters.getCurrencies().stream().map(c -> c.key).collect(Collectors.toUnmodifiableSet()),
        user.createAndGetJavaLocale());
  }
}
