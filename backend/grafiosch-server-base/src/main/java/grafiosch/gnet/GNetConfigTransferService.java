package grafiosch.gnet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.entities.GNetConfigEntity;
import grafiosch.entities.GNetEntity;
import grafiosch.entities.GNetMaintenanceWindow;
import grafiosch.entities.GNetMessage;
import grafiosch.entities.GNetMessageAnswer;
import grafiosch.entities.GNetMessageAttempt;
import grafiosch.entities.GNetSupplierDetail;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exportdelete.MySqlInsertStatementGenerator;
import grafiosch.repository.GlobalparametersJpaRepository;

/**
 * Exports and imports GTNet configuration tables as SQL scripts.
 *
 * <p>
 * Operates directly through {@link JdbcTemplate} so that imported rows replace the database state in one transaction
 * without fighting the JPA persistence context, and re-resolves {@code g.gnet.my.entry.id} against the imported rows
 * afterwards.
 * </p>
 */
@Service
public class GNetConfigTransferService {

  private static final Logger log = LoggerFactory.getLogger(GNetConfigTransferService.class);

  /** Base GTNet tables in delete order (children first). Insert order is reversed. */
  public static final String[] GTNET_BASE_TABLES_DELETE_ORDER = { GNetMessageAttempt.TABNAME,
      GNetMaintenanceWindow.TABNAME, GNetMessage.GT_NET_MESSAGE_PARAM, GNetMessage.TABNAME, GNetConfigEntity.TABNAME,
      GNetSupplierDetail.TABNAME, GNetEntity.TABNAME, GNetConfig.TABNAME, GNetMessageAnswer.TABNAME, GNet.TABNAME };

  private static final String EXPORT_FILE_EXTENSION = ".sql";

  /** Name of the export file, without extension, of an instance that has no own entry with a valid domain. */
  private static final String EXPORT_FILE_FALLBACK_NAME = "gtnet_export";

  private static final Pattern IMPORT_STATEMENT_TABLE = Pattern
      .compile("^(?:DELETE\\s+FROM|INSERT\\s+INTO|UPDATE)\\s+`([^`]+)`(?:\\s|$|\\()", Pattern.CASE_INSENSITIVE);

  private final JdbcTemplate jdbcTemplate;
  private final GlobalparametersJpaRepository globalparametersJpaRepository;
  private final GNetInstanceProbeService instanceProbeService;
  private final GNetDomainService domainService;

  public GNetConfigTransferService(JdbcTemplate jdbcTemplate,
      GlobalparametersJpaRepository globalparametersJpaRepository, GNetInstanceProbeService instanceProbeService,
      GNetDomainService domainService) {
    this.jdbcTemplate = jdbcTemplate;
    this.globalparametersJpaRepository = globalparametersJpaRepository;
    this.instanceProbeService = instanceProbeService;
    this.domainService = domainService;
  }

  /**
   * Names the export file after the host of this instance's own entry, so that the exports of several instances can be
   * told apart. Characters a file name cannot carry, such as the colons of an IPv6 address, are replaced.
   *
   * @return the host with the extension .sql, or gtnet_export.sql when there is no own entry with a valid domain
   */
  public String getExportFileName() {
    String host = domainService.hostOf(readOwnDomain());
    return (host == null ? EXPORT_FILE_FALLBACK_NAME : host.replaceAll("[^a-z0-9._-]", "_")) + EXPORT_FILE_EXTENSION;
  }

  /**
   * Exports GTNet configuration tables as SQL statements (DELETE + INSERT). Tables in {@code deleteOnlyTables} get
   * DELETE statements but are not exported (no INSERT). Tables in {@code exportAndDeleteTables} get both.
   *
   * @param exportHeader          header comment line for identifying the export type
   * @param deleteOnlyTables      tables to delete during import but not export (data rebuilt by jobs)
   * @param exportAndDeleteTables tables to both delete and export, in delete order (children first)
   * @return SQL string containing DELETE, INSERT, and UPDATE statements
   */
  public String exportGNetConfig(String exportHeader, String[] deleteOnlyTables, String[] exportAndDeleteTables) {
    StringBuilder sql = new StringBuilder();
    sql.append(exportHeader).append("\n");
    // Break self-referencing FK (reply_to -> id_g_net_message) before deleting
    sql.append("UPDATE `").append(GNetMessage.TABNAME)
        .append("` SET `reply_to` = NULL WHERE `reply_to` IS NOT NULL;\n");
    // Delete from delete-only tables first (children of exported tables)
    for (String table : deleteOnlyTables) {
      sql.append(MySqlInsertStatementGenerator.generateDeleteStatement(table));
    }
    // Delete from exported tables (children first)
    for (String table : exportAndDeleteTables) {
      sql.append(MySqlInsertStatementGenerator.generateDeleteStatement(table));
    }
    // Insert in parent-first order; g_net_message uses ordered insert (NULL reply_to first, then referencing rows)
    for (int i = exportAndDeleteTables.length - 1; i >= 0; i--) {
      String table = exportAndDeleteTables[i];
      if (GNetMessage.TABNAME.equals(table)) {
        sql.append(MySqlInsertStatementGenerator.generateInsertStatementsWithSelfRef(jdbcTemplate, table, "reply_to"));
      } else {
        sql.append(MySqlInsertStatementGenerator.generateInsertStatements(jdbcTemplate, table));
      }
    }
    return sql.toString();
  }

  /**
   * Imports GTNet configuration from a SQL export string. Validates the header marker and each statement before
   * execution. Runs within a single transaction — rolls back on any failure.
   *
   * <p>
   * The uploaded file carries GTNet tables only, never {@code globalparameters}, so the own-entry parameter
   * {@code g.gnet.my.entry.id} is re-resolved from the imported rows as part of the import: by the domain name this
   * instance identified itself with before the import, otherwise by probing each imported domain via
   * {@link GNetInstanceProbeService#isThisInstance(String, int)}. When neither identifies an entry the parameter is
   * left as it is and the failure is logged, so that a host whose public domain is not reachable from itself does not
   * lose an import over it.
   * </p>
   *
   * @param sqlStatements         the SQL export content to import
   * @param expectedHeader        the expected header comment (e.g., "-- GTNET_EXPORT_V2_BASE")
   * @param deleteOnlyTables      tables permitted in DELETE statements during import
   * @param exportAndDeleteTables tables permitted in DELETE, INSERT and UPDATE statements during import
   */
  @Transactional
  public void importGNetConfig(String sqlStatements, String expectedHeader, String[] deleteOnlyTables,
      String[] exportAndDeleteTables) {
    String trimmed = sqlStatements.strip();
    String firstLine = trimmed.lines().findFirst().orElse("").strip();
    if (firstLine.startsWith("-- GTNET_EXPORT_V1")) {
      throw new DataViolationException("g.net", "g.gtnet.import.outdated.format", null);
    }
    if (!firstLine.equals(expectedHeader)) {
      throw new DataViolationException("g.net", "g.gtnet.import.invalid.header", null);
    }
    Set<String> allowedTables = new HashSet<>(Arrays.asList(deleteOnlyTables));
    allowedTables.addAll(Arrays.asList(exportAndDeleteTables));
    // Read before the first DELETE: afterwards the row this instance identified itself with is gone. A domain name
    // survives an id renumbering, an id does not, so the domain is what carries the identity across the import.
    String previousOwnDomain = readOwnDomain();
    String[] statements = trimmed.split(";\\s*\n");
    for (String stmt : statements) {
      String cleaned = stmt.strip();
      if (cleaned.isEmpty() || cleaned.startsWith("--")) {
        continue;
      }
      validateImportStatement(cleaned, allowedTables);
      jdbcTemplate.execute(cleaned);
    }
    resolveOwnEntryAfterImport(previousOwnDomain);
  }

  /**
   * Reads the domain name of the entry {@code g.gnet.my.entry.id} names at the moment of the call.
   *
   * <p>
   * Deliberately a JDBC read rather than {@code gnetJpaRepository.findById}: the import writes through
   * {@link JdbcTemplate}, so the persistence context of this transaction would keep handing back rows the import has
   * already deleted.
   * </p>
   *
   * @return the own domain name, or null when this instance has no own entry
   */
  private String readOwnDomain() {
    Integer myEntryId = globalparametersJpaRepository.getGNetMyEntryID();
    if (myEntryId == null) {
      return null;
    }
    List<String> domains = jdbcTemplate.queryForList(
        "SELECT `domain_remote_name` FROM `" + GNet.TABNAME + "` WHERE `id_g_net` = ?", String.class, myEntryId);
    return domains.isEmpty() ? null : domains.get(0);
  }

  /**
   * Re-points {@code g.gnet.my.entry.id} at the imported row that is this instance.
   *
   * <p>
   * The import replaces every GTNet table but must not carry {@code globalparameters} rows in the uploaded file, so the
   * own-entry parameter is resolved here instead. Without it a restore into a database whose parameter was nulled -
   * which every freshly built database is - brings the own entry back into {@code g_net} while the instance keeps
   * reporting that it has no GTNet identity, and a restore that renumbers ids makes the instance treat a foreign peer
   * as itself.
   * </p>
   *
   * <p>
   * Resolution is by the domain name held before the import first, and only then by
   * {@link GNetInstanceProbeService#isThisInstance(String, int)} - the same probe {@code saveOnlyAttributes} uses to
   * claim the own entry. The probe needs the own URL to be reachable from this server, so failing to resolve leaves the
   * parameter untouched rather than rolling the import back.
   * </p>
   *
   * @param previousOwnDomain the own domain name read before the import, or null when there was none
   */
  private void resolveOwnEntryAfterImport(String previousOwnDomain) {
    Map<Integer, String> importedDomains = readImportedDomains();
    Integer resolved = findIdByDomain(importedDomains, previousOwnDomain);
    if (resolved == null) {
      resolved = findIdByThisInstance(importedDomains);
    }
    Integer currentEntryId = globalparametersJpaRepository.getGNetMyEntryID();
    if (resolved == null) {
      log.error("GTNet import could not identify the own entry among the imported domains {}; g.gnet.my.entry.id stays "
          + "{}. Set it to the id of this instance's own entry.", importedDomains.values(), currentEntryId);
      return;
    }
    if (!resolved.equals(currentEntryId)) {
      globalparametersJpaRepository.saveGNetMyEntryID(resolved);
      log.info("GTNet import moved g.gnet.my.entry.id from {} to {} ({})", currentEntryId, resolved,
          importedDomains.get(resolved));
    }
  }

  private Map<Integer, String> readImportedDomains() {
    Map<Integer, String> importedDomains = new HashMap<>();
    jdbcTemplate.queryForList("SELECT `id_g_net`, `domain_remote_name` FROM `" + GNet.TABNAME + "`").forEach(
        row -> importedDomains.put(((Number) row.get("id_g_net")).intValue(), (String) row.get("domain_remote_name")));
    return importedDomains;
  }

  private Integer findIdByDomain(Map<Integer, String> importedDomains, String domainRemoteName) {
    if (domainRemoteName == null) {
      return null;
    }
    return importedDomains.entrySet().stream().filter(entry -> domainRemoteName.equals(entry.getValue()))
        .map(Map.Entry::getKey).findFirst().orElse(null);
  }

  private Integer findIdByThisInstance(Map<Integer, String> importedDomains) {
    int connectionTimeout = GNetTimeoutHelper.resolveTimeout(null, globalparametersJpaRepository);
    List<Integer> matches = new ArrayList<>();
    for (Map.Entry<Integer, String> entry : importedDomains.entrySet()) {
      if (entry.getValue() != null && instanceProbeService.isThisInstance(entry.getValue(), connectionTimeout)) {
        matches.add(entry.getKey());
      }
    }
    if (matches.size() > 1) {
      log.error("GTNet import found {} imported entries pointing at this machine; g.gnet.my.entry.id left unchanged",
          matches.size());
      return null;
    }
    return matches.isEmpty() ? null : matches.get(0);
  }

  private void validateImportStatement(String statement, Set<String> allowedTables) {
    Matcher matcher = IMPORT_STATEMENT_TABLE.matcher(statement.strip());
    if (!matcher.find() || !allowedTables.contains(matcher.group(1))) {
      throw new DataViolationException("g.net", "g.gtnet.import.invalid.statement", null);
    }
  }
}
