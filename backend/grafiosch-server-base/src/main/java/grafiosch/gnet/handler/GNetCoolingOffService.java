package grafiosch.gnet.handler;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.GNetMessageCodeRegistry;
import grafiosch.gnet.GNetTime;
import grafiosch.gnet.SendReceivedType;
import grafiosch.repository.GNetMessageJpaRepository;

/** Resolves active cooling-off periods established by earlier GTNet responses. */
@Component
public class GNetCoolingOffService {

  private final GNetMessageJpaRepository gnetMessageJpaRepository;
  private final GNetMessageCodeRegistry messageCodeRegistry;

  public GNetCoolingOffService(GNetMessageJpaRepository gnetMessageJpaRepository,
      GNetMessageCodeRegistry messageCodeRegistry) {
    this.gnetMessageJpaRepository = gnetMessageJpaRepository;
    this.messageCodeRegistry = messageCodeRegistry;
  }

  public Optional<CoolingOffPeriod> findActive(GNet remoteGNet, byte requestCode) {
    if (remoteGNet == null) {
      return Optional.empty();
    }
    GNetMessage response = gnetMessageJpaRepository.findLatestCoolingOffResponse(remoteGNet.getIdGNet(), requestCode,
        SendReceivedType.RECEIVED.getValue(), SendReceivedType.SEND.getValue());
    if (response == null || response.getWaitDaysApply() == null || response.getWaitDaysApply() <= 0
        || !messageCodeRegistry.isRejection(response.getMessageCodeValue())) {
      // A waiting period stored with an acceptance, as older versions allowed, does not block the requester.
      return Optional.empty();
    }

    LocalDateTime now = GNetTime.now();
    LocalDateTime expiresAt = response.getTimestamp().plusDays(response.getWaitDaysApply());
    if (!now.isBefore(expiresAt)) {
      return Optional.empty();
    }
    long secondsRemaining = Math.max(1, Duration.between(now, expiresAt).getSeconds());
    long remainingDays = Math.max(1, (secondsRemaining + 86_399) / 86_400);
    GNetMessageCode responseCode = messageCodeRegistry.getByValue(response.getMessageCodeValue());
    return responseCode == null ? Optional.empty()
        : Optional.of(new CoolingOffPeriod(responseCode, remainingDays, expiresAt));
  }

  public record CoolingOffPeriod(GNetMessageCode responseCode, long remainingDays, LocalDateTime expiresAt) {
  }
}
