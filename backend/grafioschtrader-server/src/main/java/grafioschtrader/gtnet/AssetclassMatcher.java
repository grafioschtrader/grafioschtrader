package grafioschtrader.gtnet;

import java.util.List;
import java.util.Map;

import grafiosch.entities.MultilanguageString;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.gtnet.model.SubCategoryDetector;
import grafioschtrader.gtnet.model.SubCategoryScheme;

/**
 * Assigns a local asset class to a security that a GTNet peer described. Every instance keeps its own asset classes, so
 * the free text of the sub-asset class is all there is to compare once category and financial instrument agree.
 *
 * <p>
 * Only the same label counts as {@link #EXACT}. Labels such as "Stocks USA" and "Stocks UK" share most of their
 * characters and are more than 90% similar, so similarity proposes an asset class but never confirms it. The import
 * reports every other match type as a gap.
 * </p>
 */
final class AssetclassMatcher {

  /** The sub-asset class has the same label in at least one language. */
  static final String EXACT = "EXACT";
  /** The sub-asset class is only spelled similarly and may mean something else. */
  static final String SIMILAR = "SIMILAR";
  /** No similar label, but the asset class is grouped the same way, by region or by sector. */
  static final String SCHEME_MATCH = "SCHEME_MATCH";
  /** Only category and financial instrument agree. */
  static final String PARTIAL = "PARTIAL";

  private AssetclassMatcher() {
  }

  /**
   * Sets the matched asset class and the match type on the DTO. Without candidates the DTO stays unchanged.
   *
   * @param dto        the security as described by the peer
   * @param candidates the local asset classes with the category and the financial instrument of the security
   */
  static void match(SecurityGtnetLookupDTO dto, List<Assetclass> candidates) {
    if (candidates.isEmpty()) {
      return;
    }
    Assetclass similar = null;
    double bestSimilarity = 0.0;
    Assetclass sameScheme = null;
    Map<String, String> peerLabels = dto.getSubCategoryNLS();
    if (peerLabels != null) {
      for (Assetclass candidate : candidates) {
        Map<String, String> localLabels = getLabels(candidate);
        if (hasSameLabel(localLabels, peerLabels)) {
          setMatch(dto, candidate, EXACT);
          return;
        }
        double similarity = getSimilarity(localLabels, peerLabels);
        if (similarity >= SubCategoryDetector.SIMILARITY_THRESHOLD && similarity > bestSimilarity) {
          bestSimilarity = similarity;
          similar = candidate;
        }
        if (sameScheme == null && hasScheme(localLabels, dto.getSubCategoryScheme())) {
          sameScheme = candidate;
        }
      }
    }
    if (similar != null) {
      setMatch(dto, similar, SIMILAR);
    } else if (sameScheme != null) {
      setMatch(dto, sameScheme, SCHEME_MATCH);
    } else {
      setMatch(dto, candidates.getFirst(), PARTIAL);
    }
  }

  private static void setMatch(SecurityGtnetLookupDTO dto, Assetclass assetclass, String matchType) {
    dto.setMatchedAssetClassId(assetclass.getIdAssetClass());
    dto.setAssetClassMatchType(matchType);
  }

  private static Map<String, String> getLabels(Assetclass assetclass) {
    MultilanguageString subCategory = assetclass.getSubCategoryNLS();
    return subCategory.getMap() == null ? Map.of() : subCategory.getMap();
  }

  private static boolean hasSameLabel(Map<String, String> localLabels, Map<String, String> peerLabels) {
    return peerLabels.entrySet().stream()
        .anyMatch(peer -> SubCategoryDetector.isSameLabel(localLabels.get(peer.getKey()), peer.getValue()));
  }

  /** Returns the highest similarity over the languages that both instances have filled in. */
  private static double getSimilarity(Map<String, String> localLabels, Map<String, String> peerLabels) {
    return peerLabels.entrySet().stream()
        .mapToDouble(peer -> SubCategoryDetector.getSimilarity(localLabels.get(peer.getKey()), peer.getValue())).max()
        .orElse(0.0);
  }

  private static boolean hasScheme(Map<String, String> localLabels, SubCategoryScheme scheme) {
    return scheme != null && scheme != SubCategoryScheme.UNKNOWN && SubCategoryDetector.detect(localLabels) == scheme;
  }
}
