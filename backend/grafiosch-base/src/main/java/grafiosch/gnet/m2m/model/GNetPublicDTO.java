package grafiosch.gnet.m2m.model;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetEntity;
import grafiosch.gnet.GNetServerOnlineStatusTypes;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Public DTO for GTNet used in M2M communication via MessageEnvelope. Excludes gnetConfig which contains authentication
 * tokens.
 */
@Schema(description = """
    Public representation of a GTNet entry for M2M communication. Contains domain information,
    status flags, and capabilities, but excludes authentication tokens and sensitive configuration.""")
public class GNetPublicDTO {

  @Schema(description = "Unique identifier of the GTNet entry")
  @JsonProperty("idGtNet")
  private Integer idGNet;

  @Schema(description = "Base URL of the domain (e.g., 'https://example.com:8080')")
  private String domainRemoteName;

  @Schema(description = "Java timezone identifier (e.g., 'Europe/Zurich')")
  private String timeZone;

  @Schema(description = "Whether this domain's server list may be redistributed to other domains")
  private boolean spreadCapability;

  @Schema(description = "Maximum data requests this server accepts per day (null = unlimited)")
  private Integer dailyRequestLimit;

  @Schema(description = "Whether this server is currently busy")
  private boolean serverBusy;

  @Schema(description = "Current online status (UNKNOWN, ONLINE, OFFLINE)")
  private GNetServerOnlineStatusTypes serverOnline;

  @Schema(description = """
      Controls whether unknown servers can be automatically added during first handshake.
      When false, only pre-existing servers in the GTNet table can complete handshake.""")
  private boolean allowServerCreation;

  @Schema(description = "Data exchange capabilities for different entity kinds")
  @JsonProperty("gtNetEntities")
  private List<GNetEntityPublicDTO> gnetEntities = new ArrayList<>();

  @Schema(description = "Timestamp when this entry was last modified, used to determine freshness during server list exchange")
  private LocalDateTime lastModifiedTime;

  public GNetPublicDTO() {
  }

  /**
   * Creates a public DTO from a GTNet entity, excluding sensitive configuration.
   */
  public GNetPublicDTO(GNet gnet) {
    this.idGNet = gnet.getIdGNet();
    this.domainRemoteName = gnet.getDomainRemoteName();
    this.timeZone = gnet.getTimeZone();
    this.spreadCapability = gnet.isSpreadCapability();
    this.dailyRequestLimit = gnet.getDailyRequestLimit();
    this.serverBusy = gnet.isServerBusy();
    this.serverOnline = gnet.getServerOnline();
    this.allowServerCreation = gnet.isAllowServerCreation();
    this.lastModifiedTime = gnet.getLastModifiedTime();

    if (gnet.getGnetEntities() != null) {
      for (GNetEntity entity : gnet.getGnetEntities()) {
        this.gnetEntities.add(new GNetEntityPublicDTO(entity));
      }
    }
  }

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

  public boolean isServerBusy() {
    return serverBusy;
  }

  public void setServerBusy(boolean serverBusy) {
    this.serverBusy = serverBusy;
  }

  public GNetServerOnlineStatusTypes getServerOnline() {
    return serverOnline;
  }

  public void setServerOnline(GNetServerOnlineStatusTypes serverOnline) {
    this.serverOnline = serverOnline;
  }

  public boolean isAllowServerCreation() {
    return allowServerCreation;
  }

  public void setAllowServerCreation(boolean allowServerCreation) {
    this.allowServerCreation = allowServerCreation;
  }

  public List<GNetEntityPublicDTO> getGnetEntities() {
    return gnetEntities;
  }

  public void setGnetEntities(List<GNetEntityPublicDTO> gnetEntities) {
    this.gnetEntities = gnetEntities;
  }

  public LocalDateTime getLastModifiedTime() {
    return lastModifiedTime;
  }

  public void setLastModifiedTime(LocalDateTime lastModifiedTime) {
    this.lastModifiedTime = lastModifiedTime;
  }
}
