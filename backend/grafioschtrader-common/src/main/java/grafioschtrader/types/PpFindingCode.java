package grafioschtrader.types;

import java.util.Locale;

import com.fasterxml.jackson.annotation.JsonValue;

/** Stable analysis categories. Their wire representation is also the suffix of the localized diagnostic key. */
public enum PpFindingCode {
  EARLY, EXDATE, CLOSED, TRADING, REFERENCE, NEUTRAL, TAX, LOST, UNITS, QUOTATION, TRANSFER, NEGATIVE, RETIRED,
  MULTIPLE, PAIR, LIMIT, VERSION, EMPTY, PLATFORM, MINOR, IGNORED, PRIVATE, INELIGIBLE, UNRESOLVED, SPLIT, UNDECIDED,
  DIVIDEND_NO_SECURITYACCOUNT, DIVIDEND_NO_HOLDING, INACTIVE, BEFORE_PRICE, NO_CLOSE, DEVIATION, TRANSFER_TIME, EXPIRED,
  WATCH_SKIP, WATCH_MEMBERS, PRICE_SKIP, PRICE_NONE, PRICE_ADD, PRICE_LIMIT, CURRENCY, ZONE, RATE_OPEN, PRICE_CONVERTED,
  FUNDING, NO_PROPOSAL, GF_NEGATIVE, GF_EXCLUDED, SPLIT_ADJUSTED, PQ_PRICE, PQ_TAX_CREDIT, PQ_DELIVERY_VALUE,
  PQ_INTEREST, PQ_BOND_PERCENT;

  /** @return original dotted PP category shared by REST clients and the message bundle */
  @JsonValue
  public String key() {
    return name().toLowerCase(Locale.ROOT).replace('_', '.');
  }
}
