package grafioschtrader.gtnet;

import grafiosch.gnet.IExchangeKindType;

/**
 * Exchange kind types specific to Grafioschtrader.
 *
 * Defines the types of data that can be exchanged between GTNet peers, including intraday prices, historical prices,
 * security metadata, sector data, dividends and definitions of generic connectors.
 *
 * @see IExchangeKindType for the interface contract
 */
public enum GTNetExchangeKindType implements IExchangeKindType {
  LAST_PRICE((byte) 0), HISTORICAL_PRICES((byte) 1), SECURITY_METADATA((byte) 2) {
    @Override
    public boolean isSyncable() {
      return false;
    }

    @Override
    public boolean supportsPush() {
      return false;
    }

    /** Metadata is answered to every connected peer as soon as this kind is open. */
    @Override
    public boolean requiresGrant() {
      return false;
    }
  },
  /** Sector and country of equities, composition of public funds. Exchanged only as datasets and by agreement. */
  SECTOR_DATA((byte) 3) {
    @Override
    public boolean isSyncable() {
      return false;
    }

    @Override
    public boolean supportsPush() {
      return false;
    }

    @Override
    public boolean opensOnlyManually() {
      return true;
    }
  },
  /** Past dividends of public securities. Exchanged only as a dataset and by agreement. */
  DIVIDEND_DATA((byte) 4) {
    @Override
    public boolean isSyncable() {
      return false;
    }

    @Override
    public boolean supportsPush() {
      return false;
    }

    @Override
    public boolean opensOnlyManually() {
      return true;
    }
  },
  /** Definitions of generic connectors, never their prices. Exchanged only as a dataset and by agreement. */
  CONNECTOR_DEFINITION((byte) 5) {
    @Override
    public boolean isSyncable() {
      return false;
    }

    @Override
    public boolean supportsPush() {
      return false;
    }

    @Override
    public boolean opensOnlyManually() {
      return true;
    }
  };

  private final Byte value;

  private GTNetExchangeKindType(final Byte value) {
    this.value = value;
  }

  @Override
  public Byte getValue() {
    return this.value;
  }
}
