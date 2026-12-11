using System.Globalization;
using System.Text;
using PdfSharp.Drawing;
using PdfSharp.Fonts;
using PdfSharp.Pdf;

namespace LibSeat.Api;

internal static class AiReportPdf
{
    private const string FontName = "LibSeat Report";
    private static readonly object FontGate = new();

    private sealed class EmbeddedFont : IFontResolver
    {
        public FontResolverInfo? ResolveTypeface(string familyName, bool isBold, bool isItalic) =>
            familyName == FontName ? new(FontName) : null;

        public byte[]? GetFont(string faceName)
        {
            using var input = typeof(AiReportPdf).Assembly.GetManifestResourceStream("LibSeat.Ai.ReportFont.ttf")!;
            using var output = new MemoryStream();
            input.CopyTo(output);
            return output.ToArray();
        }
    }

    internal static byte[] Render(AiReportView report)
    {
        lock (FontGate) GlobalFontSettings.FontResolver ??= new EmbeddedFont();
        using var pdf = new PdfDocument();
        var english = report.Locale == "en-US";
        string Text(string key) => AiText.Message(english, "aiReportPdf." + key);
        var reportDocument = report.Document!;
        var evidence = reportDocument.Evidence;
        var metadata = evidence.GetProperty("metadata");
        if (metadata.GetProperty("contractVersion").GetString() != "online-v1") throw new AiFailure("A0400", "aiReportPdf.message");
        var current = evidence.GetProperty("current");
        var previous = evidence.GetProperty("previous");
        var filter = evidence.GetProperty("filter");
        pdf.Info.Title = Text("message2");
        using (var layout = new Layout(pdf))
        {
            layout.Text(pdf.Info.Title, 23);
            layout.Text($"{current.GetProperty("dateFrom").GetString()} — {current.GetProperty("dateTo").GetString()}", 15);
            var scope = new List<string> { filter.GetProperty("libraryName").GetString() ?? AiText.Message(english, "aiAnalyticsTools.message5") };
            if (filter.GetProperty("floor").TryGetInt32Safe(out var floor)) scope.Add(floor.ToString(CultureInfo.InvariantCulture) + Text("message30"));
            var area = filter.GetProperty("area").GetString();
            if (area is "QUIET" or "DISCUSSION" or "COMPUTER")
                scope.Add(Text(area == "QUIET" ? "message31" : area == "DISCUSSION" ? "message32" : "message33"));
            layout.Text(string.Join(" · ", scope));
            var completed = TimeZoneInfo.ConvertTime(report.CompletedAt!.Value, AiText.Zone);
            layout.Text(Text("text") + completed.ToString("yyyy-MM-dd HH:mm:ss", CultureInfo.InvariantCulture) + Text("message3"), 9);
            layout.Heading(Text("message4"));
            Period("message5", current);
            Period("message6", previous);
            layout.Text(Text("text3") + current.GetProperty("quality").GetProperty("status").GetString() +
                Text("message7") + previous.GetProperty("quality").GetProperty("status").GetString());
            foreach (var summary in report.Summary) layout.Text(summary);

            layout.Heading(Text("message8"));
            foreach (var metric in reportDocument.Metrics)
            {
                layout.Text(metric.Label + Text("message9") + metric.Current + Text("message10") + metric.Previous, 11);
                if (metric.NumeratorDenominator.Length != 0)
                    layout.Text(Text("text4") + metric.NumeratorDenominator + Text("message11") + metric.PreviousNumeratorDenominator, 9);
            }

            layout.Heading(Text("message12"));
            foreach (var row in reportDocument.Metrics) layout.Text(row.Label + AiText.Message(english, "punctuation.colon") + row.Change);
            foreach (var trend in reportDocument.Trends) layout.Chart(trend, english);
            layout.Heading(Text("message13"));
            if (report.Highlights.Count == 0) layout.Text(Text(evidence.GetProperty("comparable").GetBoolean() ? "message14" : "message15"));
            foreach (var highlight in report.Highlights) layout.Text(highlight);
            layout.Heading(AiText.Message(english, "trend.title"));
            foreach (var fact in reportDocument.Facts.Where(f => f.Id.StartsWith("T_", StringComparison.Ordinal) || f.Id.StartsWith("D_T_", StringComparison.Ordinal)))
                layout.Text($"[{fact.Id}] {fact.Text}");
            layout.Heading(AiText.Message(english, "online.processTitle"));
            foreach (var fact in reportDocument.Facts.Where(f => f.Id.StartsWith("P_", StringComparison.Ordinal)))
                layout.Text($"[{fact.Id}] {fact.Text}");
            layout.Heading(Text("message16"));
            foreach (var suggestion in report.Suggestions) layout.Text(suggestion);
            layout.Heading(Text("message17"));
            layout.Text(AiText.Message(english, "online.factNote"));
            layout.Text(Text("text6") + report.Id, 9);
            layout.Text(Text("text7") + report.Provider + " / " + report.Model + Text("message18") + report.PromptVersion +
                Text("message19") + report.TemplateVersion, 9);
            layout.Text(Text("text8") + $"{report.InputTokens} / {report.OutputTokens}" + Text("message20") +
                Text(report.UsageKnown ? "message21" : "message22") + Text("message23") + $"{report.DurationMs}ms", 9);
            layout.Text(AiText.Message(english, "online.source"));
            layout.Text(AiText.Message(english, "online.cutoff") + metadata.GetProperty("asOf").GetString());

            void Period(string heading, System.Text.Json.JsonElement period) =>
                layout.Text($"{Text(heading)} {period.GetProperty("dateFrom").GetString()} — {period.GetProperty("dateTo").GetString()} · " +
                    AiText.Message(english, period.GetProperty("periodStatus").GetString() == "IN_PROGRESS" ? "online.inProgress" : "online.complete"));
        }
        for (var i = 0; i < pdf.PageCount; i++)
        {
            var page = pdf.Pages[i];
            using var graphics = XGraphics.FromPdfPage(page, XGraphicsPdfPageOptions.Append);
            graphics.DrawString($"LIBSEAT / WEEKLY    {i + 1} / {pdf.PageCount}", new XFont(FontName, 8), XBrushes.Gray,
                new XPoint(46, page.Height.Point - 27));
        }
        using var output = new MemoryStream();
        pdf.Save(output, closeStream: false);
        return output.ToArray();
    }

    private static bool TryGetInt32Safe(this System.Text.Json.JsonElement value, out int number)
    {
        number = 0;
        return value.ValueKind == System.Text.Json.JsonValueKind.Number && value.TryGetInt32(out number);
    }

    private sealed class Layout : IDisposable
    {
        private const double Left = 46;
        private const double Width = 503;
        private readonly PdfDocument document;
        private readonly Dictionary<double, XFont> fonts = [];
        private XGraphics graphics = null!;
        private PdfPage page = null!;
        private double y;

        internal Layout(PdfDocument document)
        {
            this.document = document;
            Page();
        }

        private void Page()
        {
            graphics?.Dispose();
            page = document.AddPage();
            page.Size = PdfSharp.PageSize.A4;
            graphics = XGraphics.FromPdfPage(page);
            y = 46;
        }

        private void Ensure(double height)
        {
            if (y + height > page.Height.Point - 52) Page();
        }

        internal void Heading(string value)
        {
            Ensure(58);
            y += 9;
            graphics.DrawLine(XPens.LightGray, Left, y, Left + Width, y);
            y += 24;
            Text(value, 14);
        }

        private XFont Font(double size)
        {
            if (!fonts.TryGetValue(size, out var font)) fonts.Add(size, font = new XFont(FontName, size));
            return font;
        }

        internal void Text(string value, double size = 10)
        {
            var font = Font(size);
            var line = new StringBuilder();
            var measured = 0d;
            foreach (var rune in value.EnumerateRunes())
            {
                if (rune.Value == '\n') { Draw(); continue; }
                if (Rune.IsControl(rune)) continue;
                var glyph = rune.ToString();
                var width = graphics.MeasureString(glyph, font).Width;
                if (measured + width > Width && line.Length > 0) Draw();
                line.Append(glyph);
                measured += width;
            }
            if (line.Length > 0) Draw();
            y += 4;

            void Draw()
            {
                Ensure(size + 5);
                graphics.DrawString(line.ToString(), font, XBrushes.Black, new XPoint(Left, y));
                y += size + 5;
                line.Clear();
                measured = 0;
            }
        }

        internal void Chart(AiReportTrend chart, bool english)
        {
            Ensure(195);
            Text($"{chart.Title} ({chart.Unit})", 12);
            var top = y + 8;
            var bottom = top + 108;
            const double x = 78, width = 449;
            var max = Math.Max(1m, chart.Current.Concat(chart.Previous).MaxBy(point => point.Value)?.Value ?? 0);
            for (var step = 0; step <= 2; step++)
            {
                var tick = bottom - step * 54;
                graphics.DrawLine(XPens.LightGray, x, tick, x + width, tick);
                graphics.DrawString((max * step / 2).ToString("0.#", CultureInfo.InvariantCulture), Font(8), XBrushes.Gray, new XPoint(Left, tick));
            }

            Series(chart.Current, new XPen(XColors.Teal, 1.6));
            Series(chart.Previous, new XPen(XColors.SlateGray, 1.6) { DashStyle = XDashStyle.Dash });
            for (var i = 0; i < 7; i++)
            {
                var label = english ? CultureInfo.GetCultureInfo("en-US").DateTimeFormat.GetAbbreviatedDayName((DayOfWeek)((i + 1) % 7))
                    : AiText.Message(false, "aiReportPdf.message36") + AiText.Message(false, "aiReportPdf.message37")[i];
                graphics.DrawString(label, Font(8), XBrushes.Gray, new XPoint(x + i * width / 6 - 8, bottom + 15));
            }
            y = bottom + 31;
            Text(AiText.Message(english, "aiReportPdf.message38"), 8);
            y += 9;

            void Series(IReadOnlyList<AiReportPoint> points, XPen pen)
            {
                XPoint? last = null;
                for (var i = 0; i < points.Count; i++)
                {
                    if (points[i].Value is not { } value) { last = null; continue; }
                    var current = new XPoint(x + i * width / Math.Max(1, points.Count - 1), bottom - (double)(value / max) * 108);
                    if (last is { } prior) graphics.DrawLine(pen, prior, current);
                    else graphics.DrawEllipse(pen, current.X - 1, current.Y - 1, 2, 2);
                    last = current;
                }
            }
        }

        public void Dispose() => graphics.Dispose();
    }
}
