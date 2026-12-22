package grafiosch.entities;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;

import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.gnet.AcceptRequestTypes;
import grafiosch.gnet.GNetServerStateTypes;
import grafiosch.gnet.IExchangeKindType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

@Entity
@Table(name = GNetEntity.TABNAME)
@Schema(description = """
    This defines what can be exchanged with an instance. One entry per exchangeable information object.""")
public class GNetEntity extends BaseID<Integer> {

  public static final String TABNAME = "g_net_entity";

  /** Smallest value of {@link #maxLimit}. */
  public static final short MIN_LIMIT = 10;

  /** Largest value of {@link #maxLimit}. */
  public static final short MAX_LIMIT = 999;

  /** The {@link #maxLimit} of an entity for which none was stated. */
  public static final short DEFAULT_MAX_LIMIT = 300;

  /**
   * Registry for resolving enum names to byte values. Applications must register their IExchangeKindType enum values
   * during startup.
   */
  @Transient
  private static volatile IExchangeKindType[] exchangeKindTypes;

  /**
   * Registers the application-specific exchange kind types for JSON deserialization. This must be called during
   * application startup before any GNetEntity instances are deserialized from JSON.
   *
   * @param types the array of exchange kind type enum values from the application
   */
  public static void registerExchangeKindTypes(IExchangeKindType[] types) {
    exchangeKindTypes = types;
  }

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_g_net_entity")
  private Integer idGNetEntity;

  @Schema(description = "Reference to the parent GTNet domain entry")
  @Column(name = "id_g_net", nullable = false, insertable = false, updatable = false)
  private Integer idGNet;

  @Schema(description = "What type of information is provided? Stored as byte, application defines interpretation.")
  @Column(name = "entity_kind")
  private byte entityKind;

  @Schema(description = """
      Defines how this server handles incoming data exchange requests: AC_CLOSED (no requests),
      AC_OPEN (accepts requests), or AC_PUSH_OPEN (accepts requests and pushed updates).
      AC_PUSH_OPEN is only available for certain exchange kinds.""")
  @Column(name = "accept_request")
  @PropertyAlwaysUpdatable
  private byte acceptRequest;

  @Schema(description = """
      Server state for data sharing. Indicates whether the remote domain is available to provide
      this kind of data. Uses GNetServerStateTypes enum values.""")
  @Column(name = "server_state")
  private byte serverState;

  @Schema(description = """
      Maximum number of items that can be transferred in a single request.
      For example, 300 means a maximum of 300 items per request. Valid range: 10-999.""")
  @Column(name = "max_limit")
  @Min(value = MIN_LIMIT)
  @Max(value = MAX_LIMIT)
  private Short maxLimit = DEFAULT_MAX_LIMIT;

  @Schema(description = """
      Datasets that can be asked for within this kind, as comma-separated entries 'name:version'. For the own entry it is
      derived from the registered suppliers, for a peer it is what the peer announced. Null when there are none.""")
  @Column(name = "datasets")
  @JsonProperty(access = JsonProperty.Access.READ_ONLY)
  private String datasets;

  /**
   * The entity-specific configuration, which shares this row's primary key. {@code mappedBy} is what states that the
   * foreign key lives in {@code g_net_config_entity} - the direction the database constraint has - so that Hibernate
   * writes the configuration after this row and deletes it before it.
   */
  @Schema(description = "Entity-specific configuration for exchange settings, logging, and consumer usage")
  @OneToOne(mappedBy = "gnetEntity", fetch = FetchType.EAGER, cascade = CascadeType.ALL, orphanRemoval = true)
  private GNetConfigEntity gnetConfigEntity;

  /**
   * Gets the raw byte value of the entity kind for JPA persistence.
   *
   * @return the entity kind as a byte value
   */
  @JsonIgnore
  public byte getEntityKindValue() {
    return entityKind;
  }

  /**
   * Sets the entity kind using a raw byte value.
   *
   * @param entityKind the entity kind byte value
   */
  @JsonIgnore
  public void setEntityKindValue(byte entityKind) {
    this.entityKind = entityKind;
  }

  /**
   * Gets the entity kind value for JSON serialization. Returns the byte value which clients can interpret based on
   * their enum definitions.
   *
   * @return the entity kind as a byte value
   */
  @JsonProperty("entityKind")
  public byte getEntityKind() {
    return entityKind;
  }

  /**
   * Sets the entity kind from JSON deserialization. Accepts either a numeric byte value or a string enum name. When a
   * string is provided, it is resolved using the registered exchange kind types.
   *
   * @param value the entity kind as a Number (byte value) or String (enum name)
   * @throws IllegalArgumentException if the string value cannot be resolved to an exchange kind
   */
  @JsonSetter("entityKind")
  public void setEntityKind(Object value) {
    if (value instanceof Number number) {
      this.entityKind = number.byteValue();
    } else if (value instanceof String name) {
      this.entityKind = resolveEntityKindFromName(name);
    } else if (value != null) {
      throw new IllegalArgumentException("entityKind must be a number or string, got: " + value.getClass());
    }
  }

  /**
   * Resolves an entity kind enum name to its byte value using the registered exchange kind types.
   *
   * @param name the enum name (e.g., "HISTORICAL_PRICES")
   * @return the corresponding byte value
   * @throws IllegalArgumentException if the name cannot be resolved
   */
  private byte resolveEntityKindFromName(String name) {
    if (exchangeKindTypes != null) {
      for (IExchangeKindType type : exchangeKindTypes) {
        if (type.name().equals(name)) {
          return type.getValue();
        }
      }
    }
    throw new IllegalArgumentException("Unknown entityKind: " + name
        + ". Ensure GNetEntity.registerExchangeKindTypes() was called during application startup.");
  }

  public Integer getIdGNetEntity() {
    return idGNetEntity;
  }

  public void setIdGNetEntity(Integer idGNetEntity) {
    this.idGNetEntity = idGNetEntity;
  }

  public AcceptRequestTypes getAcceptRequest() {
    return AcceptRequestTypes.getAcceptRequestType(acceptRequest);
  }

  public void setAcceptRequest(AcceptRequestTypes acceptRequest) {
    this.acceptRequest = acceptRequest.getValue();
  }

  /**
   * Checks if this entity accepts incoming data requests.
   *
   * @return true if acceptRequest is AC_OPEN or AC_PUSH_OPEN
   */
  public boolean isAccepting() {
    return getAcceptRequest().isAccepting();
  }

  public GNetServerStateTypes getServerState() {
    return GNetServerStateTypes.getGNetServerStateType(serverState);
  }

  public void setServerState(GNetServerStateTypes serverState) {
    this.serverState = serverState.getValue();
  }

  public Integer getIdGNet() {
    return idGNet;
  }

  public void setIdGNet(Integer idGNet) {
    this.idGNet = idGNet;
  }

  public GNetConfigEntity getGnetConfigEntity() {
    return gnetConfigEntity;
  }

  /**
   * Attaches a configuration to this entity and points it back at this entity. The back reference is what carries the
   * shared primary key, so every caller must go through this setter rather than assigning the field.
   *
   * @param gnetConfigEntity the configuration to attach, null to detach
   */
  public void setGnetConfigEntity(GNetConfigEntity gnetConfigEntity) {
    this.gnetConfigEntity = gnetConfigEntity;
    if (gnetConfigEntity != null) {
      gnetConfigEntity.setGnetEntity(this);
    }
  }

  /**
   * Returns the existing GNetConfigEntity or creates a new one if none exists. The identifier of a newly created
   * configuration is derived from this entity by {@code @MapsId} when it is written, so it needs no id of its own.
   *
   * @return the existing or newly created GNetConfigEntity
   */
  public GNetConfigEntity getOrCreateConfigEntity() {
    if (gnetConfigEntity == null) {
      setGnetConfigEntity(new GNetConfigEntity());
    }
    return gnetConfigEntity;
  }

  public Short getMaxLimit() {
    return maxLimit;
  }

  public void setMaxLimit(Short maxLimit) {
    this.maxLimit = maxLimit;
  }

  public String getDatasets() {
    return datasets;
  }

  public void setDatasets(String datasets) {
    this.datasets = datasets;
  }

  @Override
  public Integer getId() {
    return idGNetEntity;
  }
}
