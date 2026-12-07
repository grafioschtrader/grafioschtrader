package grafioschtrader.report.pdf;

import java.io.IOException;

import org.springframework.stereotype.Component;

import grafioschtrader.types.PerformanceReportPreset;
import grafioschtrader.types.PerformanceReportSection;

/** Terms used by the selected content sections only; essential methodology also remains beside the figures. */
@Component
public class GlossaryRenderer implements SectionRenderer {
  public PerformanceReportSection section() {
    return PerformanceReportSection.GLOSSARY;
  }

  public void render(ReportData data, PdfDocumentWriter writer, ReportFormatter f) throws IOException {
    writer.beginSection(section(), PdfDocumentWriter.Orientation.PORTRAIT);
    var sections = data.request().sections;
    if (sections.stream().anyMatch(PerformanceReportSection::needsPeriod)) {
      writer.paragraph(f.text("gt.report.glossary.twr"));
    }
    if (sections.contains(PerformanceReportSection.HOLDINGS)
        || sections.contains(PerformanceReportSection.ALLOCATION)) {
      writer.paragraph(f.text("gt.report.holdings.method"));
      writer.paragraph(f.text("gt.report.allocation.method"));
      writer.paragraph(f.text("gt.report.glossary.holdings.markers"));
      if (sections.contains(PerformanceReportSection.HOLDINGS) && data.request().detailColumns) {
        writer.paragraph(f.text("gt.report.holdings.details.note"));
      }
    }
    if (sections.contains(PerformanceReportSection.PERFORMANCE_SUMMARY)
        || sections.contains(PerformanceReportSection.RISK_COST_METRICS)) {
      writer.paragraph(f.text("gt.report.glossary.mwr"));
      writer.paragraph(f.text("gt.report.glossary.result"));
    }
    // The risk paragraph explains the drawdown, which the charts of every selection but the short report draw as well.
    boolean drawdownChart = sections.contains(PerformanceReportSection.PERFORMANCE_CHARTS)
        && data.request().preset != PerformanceReportPreset.SHORT_REPORT;
    if (sections.contains(PerformanceReportSection.RISK_COST_METRICS) || drawdownChart) {
      writer.paragraph(f.text("gt.report.glossary.risk"));
    }
    if (sections.contains(PerformanceReportSection.RISK_COST_METRICS)) {
      writer.paragraph(f.text("gt.report.glossary.fees"));
    }
    if (data.period() != null && data.period().getBenchmark() != null
        && (sections.contains(PerformanceReportSection.BENCHMARK_COMPARISON)
            || sections.contains(PerformanceReportSection.ANNUAL_RETURNS)
            || sections.contains(PerformanceReportSection.PERIOD_WINDOWS))) {
      writer.paragraph(f.text("gt.report.glossary.benchmark"));
      writer.paragraph(f.text("gt.report.glossary.benchmark.basis"));
    }
    if (sections.contains(PerformanceReportSection.INCOME_COSTS)) {
      writer.paragraph(f.text("gt.report.recorded.costs.method"));
      writer.paragraph(f.text("gt.report.recorded.cost.ratio.method"));
      writer.paragraph(f.text("gt.report.contribution.method"));
    }
    if (data.bookings() != null) {
      writer.paragraph(f.text("gt.report.booking.conversion"));
      writer.paragraph(f.text("gt.report.transfer.method"));
    }
    if (sections.stream().anyMatch(PerformanceReportSection::needsPeriod)) {
      writer.paragraph(f.text("gt.report.glossary.markers"));
    }
  }
}
