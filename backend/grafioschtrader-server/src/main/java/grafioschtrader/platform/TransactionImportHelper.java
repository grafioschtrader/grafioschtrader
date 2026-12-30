package grafioschtrader.platform;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.ImportTransactionPos;
import grafioschtrader.entities.Security;
import grafioschtrader.platformimport.ImportProperties;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.types.ImportKnownOtherFlags;
import grafioschtrader.types.TransactionType;

/**
 * Utility class providing helper methods for transaction import operations, particularly security identification and
 * linking.
 *
 * <p>
 * This abstract utility class contains common functionality used across different transaction import implementations.
 * The primary focus is on resolving and linking financial securities to imported transaction positions based on
 * available identifiers such as ISIN codes and ticker symbols. The class implements intelligent fallback strategies to
 * maximize successful security identification while maintaining data integrity.
 * </p>
 *
 * <h3>Security Resolution Strategy</h3>
 * <p>
 * The security resolution process follows a prioritized approach: first attempting identification by ISIN code with
 * currency matching, then falling back to ISIN-only matching when a unique security exists, and finally attempting
 * ticker symbol-based identification. This strategy balances accuracy with flexibility to handle various data quality
 * scenarios commonly encountered in financial imports.
 * </p>
 */
public abstract class TransactionImportHelper {

  /**
   * Creates the import positions of the lines or rows that form one transaction. Nothing is saved.
   *
   * @param idTenant             the tenant whose private securities count as well
   * @param fileName             name of the imported file, null when a template is only checked
   * @param idTransactionHead    the import the positions belong to, null when a template is only checked
   * @param idTemplate           the template that read the values
   * @param importPropertiesList the values; amounts in minor units such as pence are converted
   * @return a modifiable list with one position, or the deposit and the withdrawal of a transfer between two accounts
   */
  public static List<ImportTransactionPos> createPositions(Integer idTenant, String fileName, Integer idTransactionHead,
      Integer idTemplate, List<ImportProperties> importPropertiesList, SecurityJpaRepository securityJpaRepository) {
    return switch (importPropertiesList.getFirst().getTransactionType()) {
    case ACCUMULATE, DIVIDEND, REDUCE, FINANCE_COST -> new ArrayList<>(List.of(createSecurityPosition(idTenant,
        fileName, idTransactionHead, idTemplate, importPropertiesList, securityJpaRepository)));
    // Bookings without a security; two of them with the same order number are a transfer
    default -> (importPropertiesList.size() == 2 ? transferSides(importPropertiesList) : importPropertiesList).stream()
        .map(importProperties -> ImportTransactionPos.createFromImportPropertiesSuccess(idTenant, fileName,
            idTransactionHead, idTemplate, importProperties))
        .collect(Collectors.toCollection(ArrayList::new));
    };
  }

  /**
   * Creates the import position of a transaction in a security and looks for the security.
   *
   * @see #createPositions
   */
  public static ImportTransactionPos createSecurityPosition(Integer idTenant, String fileName,
      Integer idTransactionHead, Integer idTemplate, List<ImportProperties> importPropertiesList,
      SecurityJpaRepository securityJpaRepository) {
    ImportTransactionPos importTransactionPos = ImportTransactionPos.createFromImportPropertiesSecuritySuccess(idTenant,
        fileName, idTransactionHead, idTemplate, importPropertiesList);
    setSecurityToImportWhenPossible(importTransactionPos, idTenant, securityJpaRepository);
    return importTransactionPos;
  }

  /**
   * Orders the two sides of a transfer between accounts of the same portfolio and derives the exchange rate from their
   * amounts when the currencies differ.
   *
   * @return the deposit and the withdrawal
   */
  private static List<ImportProperties> transferSides(List<ImportProperties> importPropertiesList) {
    int indexDeposit = importPropertiesList.getFirst().getTransactionType() == TransactionType.WITHDRAWAL ? 1 : 0;
    ImportProperties deposit = importPropertiesList.get(indexDeposit);
    ImportProperties withdrawal = importPropertiesList.get(1 - indexDeposit);
    Currencypair currencypair = deposit.getCac() == null ? null
        : DataBusinessHelper.getCurrencypairWithSetOfFromAndTo(withdrawal.getCac(), deposit.getCac());
    if (currencypair != null && deposit.getTa() != null && withdrawal.getTa() != null) {
      double exchangeRate = deposit.getCac().equals(currencypair.getFromCurrency())
          ? Math.abs(withdrawal.getTa() / deposit.getTa())
          : Math.abs(deposit.getTa() / withdrawal.getTa());
      deposit.setCex(exchangeRate);
      withdrawal.setCex(exchangeRate);
    }
    return List.of(deposit, withdrawal);
  }

  /**
   * Attempts to identify and link a security to an import transaction position using available identifiers.
   *
   * <p>
   * This method implements a comprehensive security resolution strategy that tries multiple identification approaches
   * to maximize successful linking. The process prioritizes ISIN-based identification with currency matching, provides
   * fallback options for currency mismatches, and supports ticker symbol-based identification for platforms that
   * primarily use symbols rather than ISIN codes.
   * </p>
   *
   * <h4>Resolution Process</h4>
   * <p>
   * The method follows this resolution sequence:
   * </p>
   * <ol>
   * <li><b>ISIN with Currency Match:</b> Attempts to find security by ISIN and expected currency</li>
   * <li><b>ISIN Only (Unique):</b> If currency match fails, checks for unique ISIN match across all currencies</li>
   * <li><b>Ticker Symbol:</b> Falls back to ticker symbol identification with currency preference</li>
   * </ol>
   *
   * <h4>Currency Resolution Logic</h4>
   * <p>
   * The method uses security-specific currency when available, falling back to account currency if no security currency
   * is specified. This approach ensures proper matching while accommodating different data completeness scenarios in
   * import files.
   * </p>
   *
   * <h4>Flag Management</h4>
   * <p>
   * When a security is identified through ISIN but with currency mismatch, the method sets the
   * SECURITY_CURRENCY_MISMATCH flag to alert users to potential data inconsistencies while still allowing the import to
   * proceed with the best available match.
   * </p>
   *
   * <h4>Private Securities</h4>
   * <p>
   * A private security of another tenant is treated as if it did not exist. It is neither linked nor does it make a
   * public one ambiguous.
   * </p>
   *
   * <h4>Ticker Symbol Processing</h4>
   * <p>
   * For ticker symbol identification, the method handles compound symbols (containing colons) by extracting the base
   * symbol portion, accommodating various ticker formats used by different trading platforms and data providers.
   * </p>
   *
   * @param importTransactionPos  The transaction position being processed, which may contain ISIN, ticker symbol, and
   *                              currency information for security identification
   * @param idTenant              Tenant for whom the security must be visible
   * @param securityJpaRepository Repository for querying security data using various search criteria including ISIN,
   *                              ticker symbols, and currency filters
   */
  public static void setSecurityToImportWhenPossible(ImportTransactionPos importTransactionPos, Integer idTenant,
      SecurityJpaRepository securityJpaRepository) {

    if (importTransactionPos.getIsin() != null) {
      String currency = importTransactionPos.getCurrencySecurity() == null ? importTransactionPos.getCurrencyAccount()
          : importTransactionPos.getCurrencySecurity();
      Security security = securityJpaRepository.findByIsinAndCurrency(importTransactionPos.getIsin(), currency);
      if (security != null && security.tenantHasAccess(idTenant)) {
        importTransactionPos.setSecurity(security);
      } else {
        List<Security> securities = visible(securityJpaRepository.findByIsin(importTransactionPos.getIsin()), idTenant);
        if (securities.size() == 1) {
          // When there is only one
          importTransactionPos.setSecurity(securities.get(0));
          importTransactionPos.addKnowOtherFlags(ImportKnownOtherFlags.SECURITY_CURRENCY_MISMATCH);
        }
      }
    } else if (importTransactionPos.getSymbolImp() != null) {
      // Used in corner Trader
      String currency = importTransactionPos.getCurrencySecurity() == null ? importTransactionPos.getCurrencyAccount()
          : importTransactionPos.getCurrencySecurity();
      String[] tickerSymbolParts = importTransactionPos.getSymbolImp().split(":");
      if (tickerSymbolParts.length > 0) {
        List<Security> securities = visible(
            securityJpaRepository.findByTickerSymbolAndCurrency(tickerSymbolParts[0], currency), idTenant);
        if (securities.size() == 1) {
          // With an ambiguous ticker the user has to choose
          importTransactionPos.setSecurity(securities.getFirst());
        }
      }
    }
  }

  private static List<Security> visible(List<Security> securities, Integer idTenant) {
    return securities.stream().filter(security -> security.tenantHasAccess(idTenant)).toList();
  }
}
