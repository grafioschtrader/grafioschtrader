package grafiosch.entities;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonProperty;

import grafiosch.BaseConstants;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.common.PropertyOnlyCreation;
import grafiosch.gnet.GNetServerOnlineStatusTypes;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Basic;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Represents a remote domain configuration in the GT-Network (GTNet) peer-to-peer system.
 *
 * Each GTNet entry defines a connection to another server instance with capability flags. The local instance maintains
 * one entry per known remote domain, plus an entry representing itself (identified via {@code gtnet.my.entry.id} global
 * parameter). This entity contains basic information about the server. The connection configuration (including
 * authentication tokens) is stored in the associated {@link GNetConfig} entity.
 */
@Entity
@Table(name = GNet.TABNAME)
@EntityListeners(AuditingEntityListener.class)
public class GNet extends BaseID<Integer> {

  public static final String TABNAME = "g_net";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_g_net")
  private Integer idGNet;

  @Schema(description = """
      Base URL of the remote domain (e.g., 'https://example.com:8080'). Used as the target for all M2M HTTP requests.
      When this URL resolves to the local machine's network interfaces, the entry is identified as 'my entry' and its
      ID is stored in the global parameter 'gtnet.my.entry.id'.""")
  @NotNull
  @Column(name = "domain_remote_name")
  @PropertyOnlyCreation
  private String domainRemoteName;

  @Schema(description = """
      Collection of data type configurations for this remote domain. Each entry defines
      the exchange capability for a specific data type.""")
  @OneToMany(fetch = FetchType.EAGER, cascade = CascadeType.ALL, orphanRemoval = true)
  @JoinColumn(name = "id_g_net", nullable = false)
  @PropertyAlwaysUpdatable
  private List<GNetEntity> gnetEntities = new ArrayList<>();

  @OneToOne(fetch = FetchType.EAGER)
  @JoinColumn(name = "id_g_net", referencedColumnName = "id_g_net", insertable = false, updatable = false)
  private GNetConfig gnetConfig;

  @Schema(description = """
      Java timezone identifier (e.g., 'Europe/Zurich', 'America/New_York'). Helps users understand the operating
      hours of the remote server and is used for maintenance window announcements.""")
  @Basic(optional = false)
  @NotNull
  @Size(min = 1, max = 50)
  @Column(name = "time_zone")
  @PropertyAlwaysUpdatable
  private String timeZone;

  @Schema(description = """
      Controls whether this domain's server list may be redistributed to other domains. When true, a third party
      can request and receive information about this server's known peers, enabling network discovery beyond
      direct connections.""")
  @PropertyAlwaysUpdatable
  @Column(name = "spread_capability")
  private boolean spreadCapability;

  @Schema(description = """
      For myGNet (local server): Maximum number of requests any single remote domain can make to this server per day.
      This limit protects the local server from excessive load. Set to null for unlimited requests. Ping, first
      handshake and token refresh are never charged against it, so a peer can always reach us for status and recovery.
      For remote entries: The remote server's daily request limit as communicated during handshake or message exchange.
      This indicates how many requests we can make to them per day. Consumption is tracked per peer in GNetConfig
      (dailyRequestLimitCount inbound, dailyRequestLimitRemoteCount outbound); both counters roll over on the first
      charged request of a new UTC day.""")
  @PropertyAlwaysUpdatable
  @Column(name = "daily_req_limit")
  private Integer dailyRequestLimit;

  @Schema(description = """
      This flag can be used to control which messages should still be communicated to the recipient.
      If it is true, only server status changes can be communicated to the target system.
      For your own server, this change can be set via the UI.
      Any change to this flag should be communicated to the other server immediately.""")
  @Column(name = "server_busy")
  @PropertyAlwaysUpdatable
  private boolean serverBusy;

  @Schema(description = """
      This should reflect the current status of the system. No communication will take place with a system that is offline.
      This status is communicated to the other servers by starting and stopping the server. However,
      it can also be changed via the user interface.
      Values: 0=Unknown, 1=Online, 2=Offline, 3=Out of service.""")
  @Column(name = "server_online")
  @PropertyAlwaysUpdatable
  private byte serverOnline;

  @Schema(description = """
      The date this server announced with GT_NET_OPERATION_DISCONTINUED_ALL_C as the day it goes out of operation.
      Until that date the peer is used normally; from it GNetFutureMessageDeliveryTask sets serverOnline to
      SOS_OUT_OF_SERVICE and clears this date again, so the terminal status alone carries the fact afterwards and an
      administrator who resets the status by hand is not overruled at the next run. Null when no discontinuation is
      pending.""")
  @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT)
  @Column(name = "close_start_date")
  private LocalDate closeStartDate;

  @Schema(description = """
      Controls whether unknown servers can be automatically added to this GTNet during the first handshake.
      When false, only servers that already exist in the local GTNet table can successfully complete
      a handshake - unknown servers will be rejected with GT_NET_FIRST_HANDSHAKE_REJECT_NOT_IN_LIST_S.
      When true, a handshake from an unknown server will automatically create a new GTNet entry for that server.
      Servers contained in a server list that this instance requested are added regardless of this flag.""")
  @Column(name = "allow_server_creation")
  @PropertyAlwaysUpdatable
  private boolean allowServerCreation;

  @Schema(description = """
      Timestamp when this GTNet entry was last modified. Used to determine which server has more recent information
      when exchanging server lists between peers. Automatically updated by JPA auditing.""")
  @LastModifiedDate
  @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = BaseConstants.STANDARD_DATE_TIME_FORMAT)
  @Column(name = "last_modified_time")
  private LocalDateTime lastModifiedTime;

  public Integer getIdGNet() {
    return idGNet;
  }

  public void setIdGNet(Integer idGNet) {
    this.idGNet = idGNet;
  }

  public String getDomainRemoteName() {
    return domainRemoteName;
  }

  public void setDomainRemoteName(String domainRemoteName) {
    this.domainRemoteName = domainRemoteName;
  }

  public String getTimeZone() {
    return timeZone;
  }

  public void setTimeZone(String timeZone) {
    this.timeZone = timeZone;
  }

  public boolean isSpreadCapability() {
    return spreadCapability;
  }

  public void setSpreadCapability(boolean spreadCapability) {
    this.spreadCapability = spreadCapability;
  }

  public Integer getDailyRequestLimit() {
    return dailyRequestLimit;
  }

  public void setDailyRequestLimit(Integer dailyRequestLimit) {
    this.dailyRequestLimit = dailyRequestLimit;
  }

  public GNetConfig getGnetConfig() {
    return gnetConfig;
  }

  public void setGnetConfig(GNetConfig gnetConfig) {
    this.gnetConfig = gnetConfig;
  }

  public boolean isServerBusy() {
    return serverBusy;
  }

  public void setServerBusy(boolean serverBusy) {
    this.serverBusy = serverBusy;
  }

  public boolean isAllowServerCreation() {
    return allowServerCreation;
  }

  public void setAllowServerCreation(boolean allowServerCreation) {
    this.allowServerCreation = allowServerCreation;
  }

  public LocalDateTime getLastModifiedTime() {
    return lastModifiedTime;
  }

  public void setLastModifiedTime(LocalDateTime lastModifiedTime) {
    this.lastModifiedTime = lastModifiedTime;
  }

  public List<GNetEntity> getGnetEntities() {
    return gnetEntities;
  }

  /**
   * Merges the incoming entities into the present ones. They are matched by their exchange kind, which is unique per
   * domain, and not by their id: an editor that was opened before a kind was stored sends this kind without id. Matching
   * by id would replace the stored row, and Hibernate inserts the new row before it deletes the old one.
   *
   * @param incomingEntities the entities to take over; a present kind that is missing here is removed
   */
  public void setGnetEntities(List<GNetEntity> incomingEntities) {
    if (incomingEntities == null) {
      this.gnetEntities.clear();
      return;
    }
    // Remove entities not present in the incoming list
    this.gnetEntities.removeIf(existing -> existing.getIdGNetEntity() != null && incomingEntities.stream()
        .noneMatch(incoming -> existing.getEntityKindValue() == incoming.getEntityKindValue()));
    // Update existing entities or add new ones
    for (GNetEntity incoming : incomingEntities) {
      Optional<GNetEntity> existingOpt = getEntityByKind(incoming.getEntityKindValue());
      if (existingOpt.isPresent()) {
        GNetEntity existing = existingOpt.get();
        existing.setAcceptRequest(incoming.getAcceptRequest());
        existing.setServerState(incoming.getServerState());
        existing.setMaxLimit(incoming.getMaxLimit());
        // Preserve gnetConfigEntity — do not overwrite with null from frontend
        if (incoming.getGnetConfigEntity() != null) {
          existing.setGnetConfigEntity(incoming.getGnetConfigEntity());
        }
      } else {
        incoming.setIdGNet(this.idGNet);
        this.gnetEntities.add(incoming);
      }
    }
  }

  /**
   * Gets the GNetEntity for a specific data type using raw byte value.
   *
   * @param entityKindValue the entity kind byte value to search for
   * @return Optional containing the matching GNetEntity, or empty if not found
   */
  public Optional<GNetEntity> getEntityByKind(byte entityKindValue) {
    return gnetEntities.stream().filter(e -> e.getEntityKindValue() == entityKindValue).findFirst();
  }

  @JsonProperty("serverOnline")
  public GNetServerOnlineStatusTypes getServerOnline() {
    return GNetServerOnlineStatusTypes.getGNetServerOnlineStatusType(serverOnline);
  }

  @JsonProperty("serverOnline")
  public void setServerOnline(GNetServerOnlineStatusTypes serverOnline) {
    this.serverOnline = serverOnline.getValue();
  }

  public LocalDate getCloseStartDate() {
    return closeStartDate;
  }

  public void setCloseStartDate(LocalDate closeStartDate) {
    this.closeStartDate = closeStartDate;
  }

  /**
   * Whether this peer has been taken out of operation permanently. Such a peer must not be contacted any more, and
   * neither a status check nor an inbound message may lift the status again.
   *
   * @return true when the announced discontinuation has taken effect
   */
  public boolean isOutOfService() {
    return getServerOnline() == GNetServerOnlineStatusTypes.SOS_OUT_OF_SERVICE;
  }

  /**
   * Gets or creates a GNetEntity for the specified kind using raw byte value. If the entity doesn't exist, creates a
   * new one and adds it to the collection.
   *
   * @param entityKindValue the entity kind byte value
   * @return the existing or newly created GNetEntity
   */
  public GNetEntity getOrCreateEntityByKind(byte entityKindValue) {
    return getEntityByKind(entityKindValue).orElseGet(() -> {
      GNetEntity newEntity = new GNetEntity();
      newEntity.setIdGNet(this.idGNet);
      newEntity.setEntityKindValue(entityKindValue);
      gnetEntities.add(newEntity);
      return newEntity;
    });
  }

  @Override
  public Integer getId() {
    return idGNet;
  }

}
