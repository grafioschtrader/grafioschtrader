package grafioschtrader.connector.sector;

/** Individual positions, aggregated sector weights, commodity exposure data or the composition of a GTNet peer. */
public sealed interface CompositionContent
    permits HoldingsContent, AggregatedContent, CommodityContent, PeerContent {
}
