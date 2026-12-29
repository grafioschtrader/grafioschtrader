package grafioschtrader.defect;

import java.util.List;

import grafioschtrader.types.DistributionFrequency;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    A distribution frequency other GTNet instances state for a security without a working dividend connector""")
public record FrequencyOption(@Schema(description = """
    The frequency; DF_NONE excludes a dividend connector, any other one can be combined with
    it""") DistributionFrequency frequency,
    @Schema(description = "Domains of the GTNet instances that state it") List<String> sourceDomains,
    @Schema(description = "Whether it is recommended, because nothing speaks against it") boolean recommended) {
}
