package grafioschtrader.report.pdf;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.imageio.ImageIO;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.PDFTextStripperByArea;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.dto.PerformanceReportRequest;
import grafioschtrader.report.pdf.PerformanceReportSampleWriterTest.Holding;
import grafioschtrader.reportviews.performance.IDailyExternalFlow;
import grafioschtrader.reportviews.performance.IPeriodHolding;
import grafioschtrader.reportviews.performance.PerformancePeriod;
import grafioschtrader.reportviews.performance.WeekYear;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.PerformanceReportPreset;
import grafioschtrader.types.PerformanceReportSection;

/**
 * Logo, largest positions and drawdown chart of the PDF report, with expected values fixed by hand and independent of
 * the renderer. Database-free; the sample documents go to {@code target/performance-report-samples} for visual review.
 */
class ReportExtensionsTest {

  static byte[] image(int width, int height, String format) throws IOException {
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = image.createGraphics();
    g.setColor(Color.WHITE);
    g.fillRect(0, 0, width, height);
    g.setColor(new Color(30, 80, 118));
    g.fillRect(0, 0, width, height / 2);
    g.dispose();
    var out = new ByteArrayOutputStream();
    assertTrue(ImageIO.write(image, format, out));
    return out.toByteArray();
  }

  @Test
  @DisplayName("Logo upload: PNG and JPEG accepted; too large, foreign format and unsuitable dimensions refused")
  void logoValidation() throws IOException {
    ReportLogoService.validate(image(300, 100, "png"));
    ReportLogoService.validate(image(32, 2000, "jpg"));
    assertRefused("gt.report.logo.size", new byte[ReportLogoService.MAX_BYTES + 1]);
    assertRefused("gt.report.logo.size", new byte[0]);
    assertRefused("gt.report.logo.format", image(100, 100, "gif"));
    assertRefused("gt.report.logo.format", "<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes());
    assertRefused("gt.report.logo.dimensions", image(31, 100, "png"));
    assertRefused("gt.report.logo.dimensions", image(2001, 40, "png"));
    byte[] truncated = image(300, 100, "png");
    assertRefused("gt.report.logo.dimensions", java.util.Arrays.copyOf(truncated, 40));
    assertEquals("image/png", ReportLogoService.mediaType(image(40, 40, "png")).toString());
    assertEquals("image/jpeg", ReportLogoService.mediaType(image(40, 40, "jpg")).toString());
  }

  private static void assertRefused(String key, byte[] image) {
    var exception = assertThrows(DataViolationException.class, () -> ReportLogoService.validate(image));
    assertEquals(key, exception.getDataViolation().getFirst().getMessageKey());
  }

  @Test
  @DisplayName("Logo scaling keeps the aspect ratio, fits the box and never enlarges beyond 150 dpi")
  void logoScaling() {
    // 1000 x 100 px is 480 x 48 pt at 150 dpi; the 241 pt cover box limits the width: scale 241 / 480.
    assertArrayEquals(new float[] { 241, 24.1f }, PdfDocumentWriter.logoSize(1000, 100, 241, 85), .01f);
    // 100 x 1000 px is 48 x 480 pt; the 85 pt height limits: scale 85 / 480.
    assertArrayEquals(new float[] { 8.5f, 85 }, PdfDocumentWriter.logoSize(100, 1000, 241, 85), .01f);
    // 100 x 50 px is 48 x 24 pt and fits: drawn at its natural size, not enlarged to the box.
    assertArrayEquals(new float[] { 48, 24 }, PdfDocumentWriter.logoSize(100, 50, 241, 85), .01f);
  }

  @Test
  @DisplayName("The cover logo stays inside its box, above the recipient window and left of the sender block")
  void coverLogoLeavesTheWindowFree() throws IOException {
    for (byte[] logo : List.of(image(2000, 40, "png"), image(40, 2000, "png"), image(600, 600, "jpg"))) {
      try (var writer = new PdfDocumentWriter("Title", "Scope", "", "2025", formatter(), PDRectangle.A4, logo)) {
        writer.newPage(PdfDocumentWriter.Orientation.PORTRAIT, true);
        float[] r = writer.drawLogo(CoverRenderer.LOGO_X, CoverRenderer.LOGO_TOP, CoverRenderer.LOGO_WIDTH,
            CoverRenderer.LOGO_HEIGHT);
        assertEquals(CoverRenderer.LOGO_X, r[0], .01f);
        assertEquals(CoverRenderer.LOGO_TOP, r[1] + r[3], .01f, "anchored at the top left corner");
        assertTrue(r[1] >= CoverRenderer.WINDOW_TOP + 14, "5 mm above the recipient window");
        assertTrue(r[0] + r[2] <= 337, "left of the sender block");
        assertFalse(writer.logoUnreadable());
      }
    }
  }

  @Test
  @DisplayName("With a logo the header title moves right of it; undecodable bytes leave the logo out and say so")
  void headerTitleBesideLogo() throws IOException {
    String title = "Wealth report of the family office";
    assertTrue(headerLeftText(title, null).contains("Wealth"), "without logo the title starts at the margin");
    String beside = headerLeftText(title, image(400, 100, "png"));
    assertFalse(beside.contains("Wealth"), beside);
    try (var writer = new PdfDocumentWriter(title, "Scope", "", "2025", formatter(), PDRectangle.A4,
        new byte[] { (byte) 0x89, 'P', 'N', 'G', 1, 2, 3 })) {
      assertTrue(writer.logoUnreadable());
      writer.newPage(PdfDocumentWriter.Orientation.PORTRAIT, false);
      assertNull(writer.drawLogo(0, 800, 70, 26));
    }
  }

  /** Text in the strip of the header the logo occupies, 78 pt from the left margin. */
  private static String headerLeftText(String title, byte[] logo) throws IOException {
    byte[] pdf;
    try (var writer = new PdfDocumentWriter(title, "Scope", "", "2025", formatter(), PDRectangle.A4, logo)) {
      writer.newPage(PdfDocumentWriter.Orientation.PORTRAIT, false);
      writer.paragraph("Body");
      pdf = writer.toByteArray();
    }
    try (PDDocument document = Loader.loadPDF(pdf)) {
      var stripper = new PDFTextStripperByArea();
      stripper.addRegion("logo", new Rectangle2D.Float(PdfDocumentWriter.MARGIN, 0,
          PdfDocumentWriter.HEADER_LOGO_ADVANCE - 2, 60));
      stripper.extractRegions(document.getPage(0));
      return stripper.getTextForRegion("logo");
    }
  }

  @Test
  @DisplayName("Top positions: summed per security, cash excluded, ties by name, unpriced named, at most five")
  void topPositionsRanking() {
    var cash = HoldingsReportTest.position(-1, "Cash", AssetclassType.CURRENCY_CASH, "CHF", 90000);
    var nestleA = HoldingsReportTest.position(1, "Nestlé", AssetclassType.EQUITIES, "CHF", 3000);
    var nestleB = HoldingsReportTest.position(1, "Nestlé", AssetclassType.EQUITIES, "CHF", 2500);
    var abb = HoldingsReportTest.position(2, "abb", AssetclassType.EQUITIES, "CHF", 4000);
    var alcon = HoldingsReportTest.position(3, "Alcon", AssetclassType.EQUITIES, "CHF", 4000);
    var bond = HoldingsReportTest.position(4, "Bond", AssetclassType.FIXED_INCOME, "CHF", 1000);
    var cfd = HoldingsReportTest.position(5, "CFD", AssetclassType.EQUITIES, "USD", -200);
    var etf = HoldingsReportTest.position(6, "ETF", AssetclassType.EQUITIES, "USD", 500);
    var unpriced = HoldingsReportTest.position(7, "Unpriced", AssetclassType.EQUITIES, "EUR", 0);
    unpriced.priceMissing = true;
    var data = new HoldingsData(HoldingsReportTest.summary(
        List.of(cash, nestleA, nestleB, abb, alcon, bond, cfd, etf, unpriced)));
    var top = data.topPositions(5);
    assertEquals(List.of("Nestlé", "abb", "Alcon", "Bond", "ETF"),
        top.ranked().stream().map(HoldingsData.RankedPosition::name).toList());
    assertEquals(5500, top.ranked().getFirst().value());
    assertEquals(List.of("Unpriced"), top.unranked());
    assertTrue(Double.isNaN(data.total()), "a missing price leaves the total, and so every weight, unknown");

    var few = new HoldingsData(HoldingsReportTest.summary(List.of(cash, cfd))).topPositions(5);
    assertEquals(1, few.ranked().size());
    assertEquals(-200, few.ranked().getFirst().value(), "a margin position enters with its signed value");
    assertTrue(new HoldingsData(HoldingsReportTest.summary(List.of(cash))).topPositions(5).ranked().isEmpty());
  }

  @Test
  @DisplayName("Allocation lists the top positions with long names, n/a weights for an unknown total and the unranked")
  void topPositionsInTheDocument() throws Exception {
    var cash = HoldingsReportTest.position(-1, "Cash", AssetclassType.CURRENCY_CASH, "CHF", 5000);
    var longName = HoldingsReportTest.position(1,
        "iShares Core MSCI World UCITS ETF USD (Acc) Distributing Share Class Hedged CHF", AssetclassType.EQUITIES,
        "CHF", 30000);
    var second = HoldingsReportTest.position(2, "Roche", AssetclassType.EQUITIES, "CHF", 15000);
    var unpriced = HoldingsReportTest.position(3, "Unpriced AG", AssetclassType.EQUITIES, "CHF", 0);
    unpriced.priceMissing = true;
    String text = text(PerformanceReportSampleWriterTest.generate(drawdownPeriod(),
        custom("en", Set.of(PerformanceReportSection.ALLOCATION)),
        HoldingsReportTest.summary(List.of(cash, longName, second, unpriced)), null, null));
    assertTrue(text.contains("Top 5 positions"), text);
    assertTrue(text.contains("Top 2 combined"), text);
    assertTrue(text.contains("45’000.00"), "sum of the two ranked values");
    assertTrue(text.contains("Hedged CHF"), "a long name is wrapped, never truncated");
    assertTrue(text.contains("Not ranked because the price is missing") && text.contains("Unpriced AG"), text);
  }

  @Test
  @DisplayName("Drawdown chart over a data gap with an unrecovered decline; not in the short report; glossary follows")
  void drawdownChart() throws Exception {
    PerformancePeriod period = drawdownPeriod();
    var metrics = period.getMetrics();
    assertNull(metrics.drawdownRecoveryDate(), "the fixture ends below its high");
    var series = period.getReturnSeries();
    double minimum = 0;
    for (int i = 0; i < series.size(); i++) {
      minimum = Math.min(minimum, series.underwater(i));
    }
    // High 118'000 on the 61st weekday, low 98'200 on the 121st, by hand.
    assertEquals((98200.0 / 118000 - 1) * 100, minimum * 100, 1e-9);
    assertEquals(metrics.maxDrawdownPercent(), minimum * 100, .005, "the metric is the same figure, rounded");
    for (String language : List.of("en", "de")) {
      String text = text(PerformanceReportSampleWriterTest.generate(period,
          custom(language, Set.of(PerformanceReportSection.PERFORMANCE_CHARTS))));
      boolean en = language.equals("en");
      assertTrue(text.contains(en ? "Drawdown over time" : "Drawdown-Verlauf"), text);
      assertTrue(text.contains(en ? "the high was not regained by the end of the period"
          : "das Hoch wurde bis zum Ende des Zeitraums nicht wieder erreicht"), text);
      assertTrue(text.contains(en ? "Drawdown is the decline of the linked wealth index"
          : "Drawdown ist der Rückgang des verketteten Vermögensindex"), "risk paragraph in the glossary");
    }
    var shortReport = PerformanceReportSampleWriterTest.request("en", PerformanceReportPreset.SHORT_REPORT);
    String text = text(PerformanceReportSampleWriterTest.generate(period, shortReport));
    assertFalse(text.contains("Drawdown over time"), text);
    assertFalse(text.contains("Drawdown is the decline of the linked wealth index"), text);
  }

  @Test
  @DisplayName("Sample with logo, top positions and drawdown chart in DE and EN, colour and greyscale")
  void writeSampleWithExtensions() throws Exception {
    Path dir = Path.of("target/performance-report-samples");
    Files.createDirectories(dir);
    var positions = new ArrayList<SecurityPositionSummary>();
    positions.add(HoldingsReportTest.position(-1, "Cash", AssetclassType.CURRENCY_CASH, "CHF", 12000));
    String[] names = { "Nestlé", "Novartis", "Roche", "UBS", "Zurich Insurance", "ABB", "Holcim" };
    for (int i = 0; i < names.length; i++) {
      positions.add(HoldingsReportTest.position(i + 1, names[i], i % 2 == 0 ? AssetclassType.EQUITIES
          : AssetclassType.FIXED_INCOME, i < 4 ? "CHF" : "EUR", 20000 - i * 1700));
    }
    byte[] logo = image(600, 180, "png");
    for (String language : List.of("de", "en")) {
      var request = custom(language, Set.of(PerformanceReportSection.COVER, PerformanceReportSection.ALLOCATION));
      byte[] pdf = PerformanceReportSampleWriterTest.generate(drawdownPeriod(), request,
          HoldingsReportTest.summary(positions), null, null, logo);
      String name = "extensions_" + language;
      Files.write(dir.resolve(name + ".pdf"), pdf);
      try (PDDocument document = Loader.loadPDF(pdf)) {
        String text = new PDFTextStripper().getText(document);
        assertFalse(text.contains(language.equals("de") ? "konnte nicht gelesen werden" : "could not be read"));
        var renderer = new PDFRenderer(document);
        for (int page = 0; page < document.getNumberOfPages(); page++) {
          ImageIO.write(renderer.renderImageWithDPI(page, 100), "png",
              dir.resolve(name + "_" + (page + 1) + ".png").toFile());
          ImageIO.write(renderer.renderImageWithDPI(page, 72, ImageType.GRAY), "png",
              dir.resolve(name + "_gray_" + (page + 1) + ".png").toFile());
        }
      }
    }
  }

  @Test
  @DisplayName("A stored logo that cannot be decoded is reported in the facts and the report is still produced")
  void unreadableLogoInTheFacts() throws Exception {
    var request = custom("en", Set.of(PerformanceReportSection.PERFORMANCE_CHARTS));
    String text = text(PerformanceReportSampleWriterTest.generate(drawdownPeriod(), request, null, null, null,
        new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0, 1, 2 }));
    assertTrue(text.contains("The stored logo could not be read"), text);
  }

  /**
   * Weekdays of 2025: the value rises to a high in the first quarter, falls by about a fifth to June and never regains
   * the high; a week of September is missing, which the chart must show as a gap segment.
   */
  static PerformancePeriod drawdownPeriod() throws Exception {
    List<IPeriodHolding> holdings = new ArrayList<>();
    LocalDate from = PerformanceReportSampleWriterTest.FROM;
    int index = 0;
    for (LocalDate date = from; !date.isAfter(PerformanceReportSampleWriterTest.TO); date = date.plusDays(1)) {
      if (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY
          || date.getMonthValue() == 9 && date.getDayOfMonth() >= 8 && date.getDayOfMonth() <= 12) {
        continue;
      }
      double securities = index < 60 ? 80000 + index * 300 : index < 120 ? 98000 - (index - 60) * 330 : 78200
          + (index - 120) * 60;
      holdings.add(new Holding(date, 20000, securities, 0, 100000));
      index++;
    }
    return PerformanceReportSampleWriterTest.period(WeekYear.WM_YEAR, holdings, List.<IDailyExternalFlow>of(), 0);
  }

  static PerformanceReportRequest custom(String language, Set<PerformanceReportSection> extra) {
    var request = PerformanceReportSampleWriterTest.request(language, PerformanceReportPreset.CUSTOM);
    Set<PerformanceReportSection> sections = new LinkedHashSet<>(extra);
    sections.add(PerformanceReportSection.PERFORMANCE_CHARTS);
    sections.add(PerformanceReportSection.GLOSSARY);
    request.sections = sections;
    return request;
  }

  static String text(byte[] pdf) throws IOException {
    try (PDDocument document = Loader.loadPDF(pdf)) {
      return new PDFTextStripper().getText(document).replace("\r", "").replace('\n', ' ');
    }
  }

  static ReportFormatter formatter() {
    return new ReportFormatter(Locale.ENGLISH, Locale.forLanguageTag("de-CH"),
        PerformanceReportSampleWriterTest.messages(), _ -> 2);
  }
}
