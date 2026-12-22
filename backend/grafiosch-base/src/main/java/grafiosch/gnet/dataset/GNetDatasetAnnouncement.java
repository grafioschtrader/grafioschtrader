package grafiosch.gnet.dataset;

import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The written form in which an instance announces the datasets of one exchange kind: entries {@code name:version}, sent
 * as a list and stored comma-separated in {@code g_net_entity.datasets}.
 *
 * @param name    the dataset name
 * @param version the version of its contract
 */
public record GNetDatasetAnnouncement(String name, int version) {

  /** Size of the column {@code g_net_entity.datasets}. */
  public static final int MAX_LENGTH = 500;

  private static final Pattern ENTRY = Pattern.compile("([^:]*):([1-9][0-9]{0,8})");

  private static final Comparator<GNetDatasetAnnouncement> ORDER = Comparator.comparing(GNetDatasetAnnouncement::name)
      .thenComparingInt(GNetDatasetAnnouncement::version);

  @Override
  public String toString() {
    return name + ":" + version;
  }

  /**
   * Reads one entry.
   *
   * @param entry the text {@code name:version}, may be null
   * @return the announced dataset, empty when name or version is invalid
   */
  public static Optional<GNetDatasetAnnouncement> parse(String entry) {
    Matcher matcher = ENTRY.matcher(entry == null ? "" : entry);
    return matcher.matches() && GNetDataset.isValidName(matcher.group(1))
        ? Optional.of(new GNetDatasetAnnouncement(matcher.group(1), Integer.parseInt(matcher.group(2))))
        : Optional.empty();
  }

  /**
   * Builds the stored form of a set of announcements, sorted and without duplicates.
   *
   * @param announcements the announced datasets
   * @return the comma-separated text, null for an empty set
   */
  public static String join(Collection<GNetDatasetAnnouncement> announcements) {
    Set<GNetDatasetAnnouncement> sorted = new TreeSet<>(ORDER);
    sorted.addAll(announcements);
    return sorted.isEmpty() ? null
        : sorted.stream().map(GNetDatasetAnnouncement::toString).collect(Collectors.joining(","));
  }

  /**
   * Splits the stored form into its entries.
   *
   * @param stored the comma-separated text, may be null
   * @return the entries, null when nothing is stored, so that the property is missing on the wire
   */
  public static List<String> split(String stored) {
    return stored == null || stored.isBlank() ? null : Arrays.asList(stored.split(","));
  }

  /**
   * The versions of one dataset within the stored form.
   *
   * @param stored the comma-separated text, may be null
   * @param name   the dataset name
   * @return the announced versions, possibly empty
   */
  public static Set<Integer> versionsOf(String stored, String name) {
    List<String> entries = split(stored);
    return entries == null ? Set.of()
        : entries.stream().map(GNetDatasetAnnouncement::parse).flatMap(Optional::stream)
            .filter(announcement -> announcement.name().equals(name)).map(GNetDatasetAnnouncement::version)
            .collect(Collectors.toSet());
  }
}
