package grafioschtrader.gtnet;

import java.util.Arrays;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import grafiosch.entities.GNetExchangeLog;
import grafiosch.entities.GNetSupplierDetail;
import grafiosch.gnet.GNetConfigTransferService;
import grafiosch.gnet.GNetExportTables;
import grafioschtrader.entities.GTNetHistoryquote;
import grafioschtrader.entities.GTNetInstrument;
import grafioschtrader.entities.GTNetInstrumentCurrencypair;
import grafioschtrader.entities.GTNetInstrumentSecurity;
import grafioschtrader.entities.GTNetLastprice;
import grafioschtrader.entities.GTNetSecurityImpGap;
import grafioschtrader.entities.GTNetSecurityImpHead;
import grafioschtrader.entities.GTNetSecurityImpPos;
import grafioschtrader.entities.GTNetSupplierDetailHist;
import grafioschtrader.entities.GTNetSupplierDetailLast;

/**
 * Widens the library GTNet export to the tables Grafioschtrader adds on top of it: the price pool, the supplier detail
 * subclasses and the security-import staging tables.
 *
 * <p>
 * The marker is {@code -- GTNET_EXPORT_V2}; a file of the previous {@code V1} format addresses the pre-rename library
 * table and column names and is refused on import.
 * </p>
 */
@Component
public class GTNetExportTablesGT implements GNetExportTables {

  private static final String EXPORT_HEADER = "-- GTNET_EXPORT_V2";

  /** Tables that are deleted during import but not exported (data is rebuilt by background jobs). */
  private static final String[] DELETE_ONLY_TABLES = { GTNetSecurityImpGap.TABNAME, GTNetSecurityImpPos.TABNAME,
      GTNetSecurityImpHead.TABNAME, GTNetHistoryquote.TABNAME, GTNetLastprice.TABNAME, GTNetInstrumentSecurity.TABNAME,
      GTNetInstrumentCurrencypair.TABNAME, GTNetInstrument.TABNAME, GTNetSupplierDetailHist.TABNAME,
      GTNetSupplierDetailLast.TABNAME, GNetSupplierDetail.TABNAME };

  /**
   * App tables that are exported and deleted, combined with the base tables. {@code g_net_supplier_detail} is taken out
   * of the base list because here it is a rebuildable parent of the hist/last subclasses and therefore belongs to
   * {@link #DELETE_ONLY_TABLES}.
   */
  private static final String[] EXPORT_AND_DELETE_TABLES = Stream.concat(Stream.of(GNetExchangeLog.TABNAME),
      Arrays.stream(GNetConfigTransferService.GTNET_BASE_TABLES_DELETE_ORDER)
          .filter(t -> !GNetSupplierDetail.TABNAME.equals(t)))
      .toArray(String[]::new);

  @Override
  public String header() {
    return EXPORT_HEADER;
  }

  @Override
  public String[] deleteOnlyTables() {
    return DELETE_ONLY_TABLES;
  }

  @Override
  public String[] exportAndDeleteTables() {
    return EXPORT_AND_DELETE_TABLES;
  }
}
