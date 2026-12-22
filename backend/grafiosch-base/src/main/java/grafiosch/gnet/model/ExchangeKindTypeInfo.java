package grafiosch.gnet.model;

import grafiosch.gnet.IExchangeKindType;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * DTO that exposes exchange kind type metadata to the frontend. Allows the frontend to dynamically build entity kind
 * lists and determine per-kind capabilities (push support, syncability) without hardcoding enum values.
 */
@Schema(description = """
    Metadata about an exchange kind type, including its name, numeric value, and capability flags.
    Sent to the frontend so it can dynamically build entity configurations.""")
public class ExchangeKindTypeInfo {

  @Schema(description = "Enum constant name, e.g. 'LAST_PRICE'")
  public String name;

  @Schema(description = "Byte value used for serialization, e.g. 0")
  public byte value;

  @Schema(description = "Whether this kind supports AC_PUSH_OPEN mode")
  public boolean supportsPush;

  @Schema(description = "Whether this kind participates in bulk synchronization")
  public boolean syncable;

  @Schema(description = """
      Whether a dataset query of this kind needs an accepted data exchange with the asking peer. Without this
      requirement, queries continue after a revocation as long as the own kind is open.""")
  public boolean requiresGrant;

  @Schema(description = "Whether the own kind stays closed until an administrator opens it")
  public boolean opensOnlyManually;

  public ExchangeKindTypeInfo() {
  }

  public ExchangeKindTypeInfo(IExchangeKindType kind) {
    this.name = kind.name();
    this.value = kind.getValue();
    this.supportsPush = kind.supportsPush();
    this.syncable = kind.isSyncable();
    this.requiresGrant = kind.requiresGrant();
    this.opensOnlyManually = kind.opensOnlyManually();
  }
}
