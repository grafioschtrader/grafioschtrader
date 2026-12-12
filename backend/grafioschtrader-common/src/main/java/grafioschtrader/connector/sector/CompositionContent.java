package grafioschtrader.connector.sector;

/** A source supplies either individual positions or weights already grouped by sector. */
public sealed interface CompositionContent permits HoldingsContent, AggregatedContent {
}
