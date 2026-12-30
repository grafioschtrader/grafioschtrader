package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.entities.GNet;
import grafiosch.gnet.GNetTime;
import grafioschtrader.gtnet.GTNetExchangeKindType;
import grafioschtrader.gtnet.model.msg.ExchangeSyncMsg;
import grafioschtrader.gtnet.model.msg.ExchangeSyncMsg.ExchangeSyncItem;

/**
 * A peer refuses an exchange sync that is longer than the limit it publishes and counts the refusal as a violation.
 * Enough of them block the price and dataset exchange as well, so no request may exceed that limit.
 */
class GTNetExchangeSyncBatchTest {

  @Test
  @DisplayName("622 items reach a peer with the limits 300 and 800 in three requests, only the first asks for its list")
  void aLongListIsSplitByTheSmallerLimit() {
    List<ExchangeSyncItem> items = items(622);

    List<ExchangeSyncMsg> requests = GTNetExchangeSyncService.splitIntoRequests(peer(300, 800), null, items);

    assertThat(requests).extracting(ExchangeSyncMsg::getItemCount).containsExactly(300, 300, 22);
    assertThat(requests.stream().flatMap(request -> request.items.stream())).containsExactlyElementsOf(items);
    assertThat(requests.getFirst().sinceTimestamp).isNull();
    assertThat(requests.subList(1, 3)).allMatch(request -> request.sinceTimestamp.isAfter(GNetTime.now()));
  }

  @Test
  @DisplayName("A list of exactly the limit is one request, and an empty list still asks for the changes of the peer")
  void aShortListIsOneRequest() {
    LocalDateTime since = LocalDateTime.of(2026, 3, 29, 19, 28);

    assertThat(GTNetExchangeSyncService.splitIntoRequests(peer(300, 800), since, items(300))).singleElement()
        .satisfies(request -> assertThat(request.getItemCount()).isEqualTo(300));
    assertThat(GTNetExchangeSyncService.splitIntoRequests(peer(300, 800), since, List.of())).singleElement()
        .satisfies(request -> assertThat(request.sinceTimestamp).isEqualTo(since));
  }

  private static GNet peer(int lastPriceLimit, int historyLimit) {
    GNet peer = new GNet();
    peer.getOrCreateEntityByKind(GTNetExchangeKindType.LAST_PRICE.getValue()).setMaxLimit((short) lastPriceLimit);
    peer.getOrCreateEntityByKind(GTNetExchangeKindType.HISTORICAL_PRICES.getValue()).setMaxLimit((short) historyLimit);
    // Not syncable, so its small limit must not matter
    peer.getOrCreateEntityByKind(GTNetExchangeKindType.SECURITY_METADATA.getValue()).setMaxLimit((short) 10);
    return peer;
  }

  private static List<ExchangeSyncItem> items(int count) {
    return IntStream.range(0, count).mapToObj(i -> ExchangeSyncItem.forSecurity("ISIN" + i, "CHF", true, true))
        .toList();
  }
}
