package grafioschtrader.connector.sector;

import java.util.List;

/** Positions of the whole fund, including cash, derivatives and positions that have no identifier. */
public record HoldingsContent(List<RawPosition> positions) implements CompositionContent {

  public HoldingsContent {
    positions = List.copyOf(positions);
  }
}
