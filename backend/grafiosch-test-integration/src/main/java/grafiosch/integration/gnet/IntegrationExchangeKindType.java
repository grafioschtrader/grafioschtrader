package grafiosch.integration.gnet;

import grafiosch.gnet.IExchangeKindType;

/**
 * The exchange kinds of the reusable integration host.
 *
 * <p>
 * Registering exchange kinds is an application obligation: {@code ExchangeKindTypeRegistry} and the static array behind
 * {@code GNetEntity.registerExchangeKindTypes} are filled from the consuming application alone. Without them
 * {@code GNetWithMessages.exchangeKindTypes} comes back empty, the GTNet setup table renders no per-kind columns, the
 * peer edit dialog renders no batch entity table and no kind can be requested from a peer - so this host has to supply
 * its own, exactly as it supplies the tenant entity.
 * </p>
 *
 * <p>
 * The constants are deliberately host-owned rather than a copy of the Grafioschtrader kinds, and they cover both sides
 * of every flag so the library behaviour that branches on them is exercised: {@link #INTEGRATION_STREAM} is syncable
 * and push-capable, {@link #INTEGRATION_LOOKUP} is neither. The latter is what makes
 * {@code GNetJpaRepositoryImpl.validateEntityPushSupport} reject {@code AC_PUSH_OPEN} and what keeps a kind out of the
 * syncable column group. {@link #INTEGRATION_LOOKUP} also needs no agreement for a dataset query, and
 * {@link #INTEGRATION_MANUAL} is the kind only an administrator opens.
 * </p>
 */
public enum IntegrationExchangeKindType implements IExchangeKindType {

  /** Bulk-synchronised, push-capable exchange kind - the ordinary case. */
  INTEGRATION_STREAM((byte) 0),

  /** On-demand lookup kind: excluded from bulk sync and not configurable as {@code AC_PUSH_OPEN}. */
  INTEGRATION_LOOKUP((byte) 1) {
    @Override
    public boolean isSyncable() {
      return false;
    }

    @Override
    public boolean supportsPush() {
      return false;
    }

    @Override
    public boolean requiresGrant() {
      return false;
    }
  },

  /** Kind that is shared only after a deliberate decision: closed until an administrator opens it. */
  INTEGRATION_MANUAL((byte) 2) {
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

  private IntegrationExchangeKindType(final Byte value) {
    this.value = value;
  }

  @Override
  public Byte getValue() {
    return this.value;
  }
}
