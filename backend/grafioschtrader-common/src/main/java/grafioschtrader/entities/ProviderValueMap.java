package grafioschtrader.entities;

import java.io.Serializable;
import java.util.Objects;

import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SectorTaxonomy;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

/**
 * Administrator mapping of a provider key in one dataset to a sector, a holding type or a MIC. The dataset is part of
 * the key because a provider can use different spellings in its feeds. An absent row leaves the key unresolved.
 */
@Entity
@Table(name = ProviderValueMap.TABNAME)
@IdClass(ProviderValueMap.ProviderValueMapKey.class)
@Schema(description = "Administrator mapping of a provider key in one dataset to a sector, a holding type or a MIC")
public class ProviderValueMap {
  public static final String TABNAME = "provider_value_map";

  @Id
  @Column(name = "source")
  private byte source;

  @Schema(description = "Dataset within the source, for example holdings or sectors")
  @Id
  @Column(name = "dataset", length = 30)
  private String dataset;

  @Id
  @Column(name = "provider_key", length = 80)
  private String providerKey;

  @Schema(description = "Economic sector name, holding type name or market identifier code, depending on the dataset")
  @Column(name = "target", length = 30, nullable = false)
  private String target;

  @Schema(description = "Provider taxonomy for a sector key, null for other datasets")
  @Column(name = "taxonomy")
  private Byte taxonomy;

  public SectorSource getSource() {
    return SectorSource.getByValue(source);
  }

  public void setSource(SectorSource source) {
    this.source = source.getValue();
  }

  public String getDataset() {
    return dataset;
  }

  public void setDataset(String dataset) {
    this.dataset = dataset;
  }

  public String getProviderKey() {
    return providerKey;
  }

  public void setProviderKey(String providerKey) {
    this.providerKey = providerKey;
  }

  public String getTarget() {
    return target;
  }

  public void setTarget(String target) {
    this.target = target;
  }

  public SectorTaxonomy getTaxonomy() {
    return taxonomy == null ? null : SectorTaxonomy.getByValue(taxonomy);
  }

  public void setTaxonomy(SectorTaxonomy taxonomy) {
    this.taxonomy = taxonomy == null ? null : taxonomy.getValue();
  }

  /** Composite primary key of {@link ProviderValueMap}. */
  public static class ProviderValueMapKey implements Serializable {
    private static final long serialVersionUID = 1L;

    private byte source;
    private String dataset;
    private String providerKey;

    public ProviderValueMapKey() {
    }

    public ProviderValueMapKey(byte source, String dataset, String providerKey) {
      this.source = source;
      this.dataset = dataset;
      this.providerKey = providerKey;
    }

    @Override
    public boolean equals(Object o) {
      return o instanceof ProviderValueMapKey k && source == k.source && Objects.equals(dataset, k.dataset)
          && Objects.equals(providerKey, k.providerKey);
    }

    @Override
    public int hashCode() {
      return Objects.hash(source, dataset, providerKey);
    }
  }
}
