package grafioschtrader.defect;

import java.util.Map;
import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import grafioschtrader.types.DefectResearchEvent;

/**
 * The words with which publishers state an event, in English, German, French and Italian. Each of them has to state the
 * event on its own: "called" or "Kündigung" alone may mean something else. A negation is not recognized; the
 * administrator sees it in the quotation.
 */
final class DefectEventTerms {

  private static final String DELISTING = """
      delist\\w*|dekotier\\w*|widerruf der (?:börsen)?zulassung|ceas(?:e|es|ed|ing) (?:to be traded|to trade|trading)
      |(?:removed|withdrawn) from (?:listing|trading)|einstellung der (?:börsen)?notierung|börsennotierung eingestellt
      |radiation de la (?:cote|cotation|bourse)|(?:revoca|cancellazione) dalla quotazione""";

  private static final Map<DefectResearchEvent, Pattern> TERMS = Map.of(DefectResearchEvent.DELISTED,
      pattern(DELISTING), DefectResearchEvent.LIQUIDATED, pattern("""
          liquidat\\w*|liquidier\\w*|terminating (?:sub-?\\s?)?funds?|terminate the (?:\\w+ ){0,2}(?:sub-?)?funds?
          |termination of the (?:sub-?)?funds?|(?:fonds)?auflösung (?:des|der) (?:teil)?fonds\\w*|fondsauflösung
          |fonds (?:wird|wurde) aufgelöst|dissolution|dissolved|liquidazion\\w*"""), DefectResearchEvent.REDEEMED_EARLY,
      pattern("""
          early (?:redemption|repayment)|redeemed early|called for redemption|redemption prior to maturity
          |vorzeitig\\w* (?:rückzahlung|rückgezahlt|zurückgezahlt|zurückbezahlt|kündigung|gekündigt|getilgt)
          |kündigung der anleihe|rembours\\w* (?:anticipé\\w*|par anticipation)|rimborso anticipato"""),
      DefectResearchEvent.INSOLVENT, pattern("""
          insolven\\w*|insolvabilité|bankrupt\\w*|chapter 11|konkurs\\w*|faillite|fallimento
          |liquidazione giudiziale"""), DefectResearchEvent.SUSPENDED, pattern("""
          trading (?:\\w+ ){0,4}suspended|suspen(?:ded|sion) (?:from|of) (?:\\w+ )?trading|trading halt\\w*
          |halted from trading|handelsaussetzung|vom handel ausgesetzt|handel (?:\\w+ ){0,4}ausgesetzt
          |aussetzung (?:des handels|der (?:kurs)?notierung)|suspension de la cotation
          |sospension\\w* (?:dalle|delle) negoziazioni"""), DefectResearchEvent.TRADING_LINE_REMOVED,
      pattern(DELISTING + "|(?:removal|removed) from trading|trading lines?|handelslinien?"),
      DefectResearchEvent.STILL_TRADED, pattern("""
          last (?:price|trade|sale)|clos(?:e|ing price)|volume|traded|trades
          |schlusskurs|letzter kurs|kurs|gehandelt|umsatz|volumen|eröffnung
          |cours|clôture|prezzo|chiusura"""));

  /** The label or the words beside the last day on which the security was traded. */
  private static final Pattern LAST_TRADING_DAY = pattern("""
      last (?:trading|trade) da(?:te|y)|last day of trading|letzter handelstag
      |dernier jour de (?:négociation|cotation|bourse)|ultimo giorno di (?:negoziazione|contrattazione)""");

  /** Words between a takeover and its completion that say it has not happened yet. */
  private static final String NOT_YET = "(?!(?:expected|anticipated|will|would|may|could|shall|to|if|until|before"
      + "|once|not|soll|wird|nicht)\\b)";

  private static final Pattern COMPLETED_TAKEOVER = pattern(("""
      (?:merger|acquisition|takeover|squeeze-?out) (?:NOT_YET[\\w-]+ ){0,4}(?:closed|completed|consummated)
      |(?:fusion|übernahme|verschmelzung|squeeze-?out) (?:NOT_YET[\\w.-]+ ){0,5}(?:vollzogen|abgeschlossen)""")
      .replace("NOT_YET", NOT_YET));

  /** An exchange, which tells a line on the end of a listing from one with the date of a publication. */
  private static final Pattern EXCHANGE = pattern("""
      \\w*börse\\w*|exchanges?|bourse|borsa|freiverkehr|open market|münchen|munich|stuttgart|frankfurt|hamburg|berlin
      |düsseldorf|hannover|xetra|tradegate""");

  private DefectEventTerms() {
  }

  private static Pattern pattern(String alternatives) {
    return Pattern.compile("(?iU)(?<![\\p{L}\\p{N}])(?:" + alternatives.replace("\n", "") + ")(?![\\p{L}\\p{N}])");
  }

  /** Position of the first word that states the event. */
  static OptionalInt find(DefectResearchEvent event, String text) {
    Matcher matcher = TERMS.get(event).matcher(text);
    return matcher.find() ? OptionalInt.of(matcher.start()) : OptionalInt.empty();
  }

  /** Position of the first words that report a completed takeover, which ends the listing of its target. */
  static OptionalInt findCompletedTakeover(String text) {
    Matcher matcher = COMPLETED_TAKEOVER.matcher(text);
    return matcher.find() ? OptionalInt.of(matcher.start()) : OptionalInt.empty();
  }

  /** Whether a text names a last trading day. */
  static boolean namesLastTradingDay(String text) {
    return LAST_TRADING_DAY.matcher(text).find();
  }

  /** Whether a line speaks of the end of a listing at a certain exchange. */
  static boolean endsListingAtExchange(String line) {
    return find(DefectResearchEvent.DELISTED, line).isPresent() && EXCHANGE.matcher(line).find();
  }
}
