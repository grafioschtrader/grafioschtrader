package grafioschtrader.task.exec;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.GNet;
import grafioschtrader.entities.GTNetSecurityImpGap;
import grafioschtrader.entities.GTNetSecurityImpHead;
import grafioschtrader.entities.GTNetSecurityImpPos;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.repository.GTNetSecurityImpPosJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.GapCodeType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** Which gaps of the GTNet import are shown for a position, depending on the connectors its security has by now. */
@GTIntegrationTestContext
@Transactional
class GTNetSecurityImportGapIntegrationTest {

  private static final String ISIN = "CH0012032048";
  private static final String CURRENCY = "NOK";

  @Autowired
  private GTNetSecurityImportTask importTask;
  @Autowired
  private GTNetSecurityImpPosJpaRepository positions;
  @Autowired
  private JdbcTemplate jdbc;
  @PersistenceContext
  private EntityManager em;

  private Integer idTenant;
  private GTNetSecurityImpHead head;
  private GTNetSecurityImpPos position;

  @BeforeEach
  void positionWithGaps() {
    idTenant = jdbc.queryForObject("SELECT MIN(id_tenant) FROM tenant", Integer.class);
    head = new GTNetSecurityImpHead(idTenant, "Gap test", null);
    em.persist(head);
    position = new GTNetSecurityImpPos(head.getId(), ISIN, null, CURRENCY);
    em.persist(position);
    var peer = new GNet();
    peer.setDomainRemoteName("https://gap-test.example");
    peer.setTimeZone("UTC");
    em.persist(peer);
    for (GapCodeType type : List.of(GapCodeType.ASSET_CLASS, GapCodeType.INTRADAY_CONNECTOR,
        GapCodeType.HISTORY_CONNECTOR, GapCodeType.DIVIDEND_CONNECTOR, GapCodeType.SPLIT_CONNECTOR)) {
      em.persist(new GTNetSecurityImpGap(position.getId(), peer.getIdGNet(), type, "gaptest"));
    }
    em.flush();
  }

  @Test
  @DisplayName("Without a security all gaps are shown, whatever they are about")
  void withoutSecurity() {
    assertThat(shownGaps()).containsExactlyInAnyOrder(GapCodeType.ASSET_CLASS, GapCodeType.INTRADAY_CONNECTOR,
        GapCodeType.HISTORY_CONNECTOR, GapCodeType.DIVIDEND_CONNECTOR, GapCodeType.SPLIT_CONNECTOR);
  }

  @Test
  @DisplayName("A gap is shown for a linked security until it has a connector for this feed, and stays stored")
  void linkedSecurity() {
    Security security = linkSecurity();
    assertThat(shownGaps()).hasSize(5);

    security.setIdConnectorHistory("gt.datafeed.yahoo");
    assertThat(shownGaps()).containsExactlyInAnyOrder(GapCodeType.ASSET_CLASS, GapCodeType.INTRADAY_CONNECTOR,
        GapCodeType.DIVIDEND_CONNECTOR, GapCodeType.SPLIT_CONNECTOR);

    security.setIdConnectorIntra("gt.datafeed.yahoo");
    security.setIdConnectorDividend("gt.datafeed.yahoo");
    assertThat(shownGaps()).containsExactlyInAnyOrder(GapCodeType.ASSET_CLASS, GapCodeType.SPLIT_CONNECTOR);

    em.flush();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM gt_net_security_imp_gap WHERE id_gt_net_security_imp_pos = ?",
        Integer.class, position.getId())).isEqualTo(5);
  }

  private List<GapCodeType> shownGaps() {
    List<GTNetSecurityImpPos> shown = positions.findByIdGtNetSecurityImpHeadAndIdTenant(head.getId(), idTenant);
    assertThat(shown).hasSize(1);
    return shown.getFirst().getGaps().stream().map(GTNetSecurityImpGap::getGapCodeType).toList();
  }

  private Security linkSecurity() {
    var dto = new SecurityGtnetLookupDTO();
    dto.setIsin(ISIN);
    dto.setName("Gap test");
    dto.setCurrency(CURRENCY);
    dto.setActiveFromDate(LocalDate.of(2020, 1, 2));
    dto.setMatchedAssetClassId(jdbc.queryForObject(
        "SELECT MIN(id_asset_class) FROM assetclass WHERE category_type = 0 AND spec_invest_instrument = 0",
        Integer.class));
    Security security = importTask.createSecurityFromDTO(dto);
    position.setSecurity(security);
    em.flush();
    return security;
  }
}
