using System.Globalization;
using System.Xml;
using DocumentFormat.OpenXml;
using DocumentFormat.OpenXml.Packaging;
using DocumentFormat.OpenXml.Spreadsheet;

namespace LibSeat.Api;

internal static class ReservationWorkbook
{
    internal const string ContentType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private static readonly string[] EnglishHeaders =
    [
        "No.", "Library", "Seat number", "Floor", "Area", "Reservation date", "Start time", "End time",
        "Duration (minutes)", "Status", "Check-in time", "Cancellation time", "Cancellation reason", "Created at", "Completed at"
    ];

    private static readonly string[] ChineseHeaders =
    [
        "序号", "图书馆", "座位号", "楼层", "区域", "预约日期", "开始时间", "结束时间", "时长（分钟）",
        "状态", "签到时间", "取消时间", "取消原因", "创建时间", "完成时间"
    ];

    internal static byte[] Create(IReadOnlyList<AdminReservationResponse> rows, bool admin, bool english, CancellationToken ct)
    {
        using var stream = new MemoryStream();
        using (var document = SpreadsheetDocument.Create(stream, SpreadsheetDocumentType.Workbook))
        {
            var workbook = document.AddWorkbookPart();
            workbook.Workbook = new Workbook(new BookViews(new WorkbookView()));
            workbook.AddNewPart<WorkbookStylesPart>().Stylesheet = HeaderStyles();
            var worksheet = workbook.AddNewPart<WorksheetPart>();
            var data = new SheetData();
            var headers = english ? EnglishHeaders : ChineseHeaders;
            if (admin)
                headers = [headers[0], english ? "Student or staff ID" : "学号/工号", english ? "Name" : "姓名", ..headers[1..]];

            var widths = new int[headers.Length];
            AppendRow(headers, header: true);
            var rowNumber = 1;
            foreach (var row in rows)
            {
                ct.ThrowIfCancellationRequested();
                var number = rowNumber++;
                object[] columns =
                [
                    row.LibraryName, row.SeatNo, row.Floor, Area(row.Area, english), Format(row.Date, "yyyy-MM-dd"),
                    Format(row.StartTime, "HH:mm"), Format(row.EndTime, "HH:mm"),
                    (row.EndTime.Ticks - row.StartTime.Ticks) / TimeSpan.TicksPerMinute, Status(row.Status, english),
                    Timestamp(row.CheckinAt), Timestamp(row.CancelledAt), row.CancelReason ?? "", Timestamp(row.CreatedAt),
                    Timestamp(row.CompletedAt)
                ];
                AppendRow(admin ? [number, row.UserNo, row.RealName, ..columns] : [number, ..columns], header: false);
            }

            var sheetView = new SheetView(new Pane
            {
                VerticalSplit = 1, TopLeftCell = "A2", ActivePane = PaneValues.BottomLeft, State = PaneStateValues.Frozen
            }) { WorkbookViewId = 0 };
            var columnWidths = new Columns();
            for (var i = 0; i < widths.Length; i++)
            {
                var index = (uint)i + 1;
                columnWidths.Append(new Column { Min = index, Max = index, Width = Math.Min(widths[i] + 2, 58), CustomWidth = true });
            }
            worksheet.Worksheet = new Worksheet(new SheetViews(sheetView), columnWidths, data);
            workbook.Workbook.Append(new Sheets(new Sheet
            {
                Id = workbook.GetIdOfPart(worksheet), SheetId = 1, Name = english ? "Reservations" : "预约记录"
            }));

            void AppendRow(object[] values, bool header)
            {
                var row = new Row();
                for (var i = 0; i < values.Length; i++)
                {
                    var value = values[i];
                    var cell = new Cell();
                    if (header) cell.StyleIndex = 1;
                    var text = Convert.ToString(value, CultureInfo.InvariantCulture)!;
                    if (value is string)
                    {
                        cell.DataType = CellValues.InlineString;
                        cell.InlineString = new InlineString(new Text(SpreadsheetText(text)) { Space = SpaceProcessingModeValues.Preserve });
                    }
                    else
                    {
                        cell.DataType = CellValues.Number;
                        cell.CellValue = new CellValue(text);
                    }
                    widths[i] = Math.Max(widths[i], text.Sum(character => character < 128 ? 1 : 2));
                    row.Append(cell);
                }
                data.Append(row);
            }
        }
        return stream.ToArray();
    }

    private static Stylesheet HeaderStyles() => new(
        new Fonts(new Font(), new Font(new Bold())),
        new Fills(
            new Fill(new PatternFill { PatternType = PatternValues.None }),
            new Fill(new PatternFill { PatternType = PatternValues.Gray125 }),
            new Fill(new PatternFill(new ForegroundColor { Indexed = 22 }, new BackgroundColor { Indexed = 64 })
                { PatternType = PatternValues.Solid })),
        new Borders(new Border(), new Border(new BottomBorder { Style = BorderStyleValues.Thin })),
        new CellStyleFormats(new CellFormat()),
        new CellFormats(new CellFormat(), new CellFormat
        {
            FontId = 1, FillId = 2, BorderId = 1, ApplyFont = true, ApplyFill = true, ApplyBorder = true
        }));

    private static string Format(IFormattable value, string format) => value.ToString(format, CultureInfo.InvariantCulture);

    private static string SpreadsheetText(string value)
    {
        // PostgreSQL can store control characters that spreadsheet XML cannot represent.
        char[]? sanitized = null;
        for (var i = 0; i < value.Length; i++)
        {
            var character = value[i];
            if (!XmlConvert.IsXmlChar(character) && !char.IsSurrogate(character))
                (sanitized ??= value.ToCharArray())[i] = '?';
        }
        return sanitized is null ? value : new string(sanitized);
    }

    private static string Timestamp(DateTimeOffset? value) => value is { } timestamp ? Format(timestamp, "yyyy-MM-dd HH:mm") : "";

    private static string Area(string area, bool english) => area switch
    {
        "QUIET" => english ? "Quiet area" : "安静区",
        "DISCUSSION" => english ? "Discussion area" : "研讨区",
        "COMPUTER" => english ? "Computer area" : "机房区",
        _ => ""
    };

    private static string Status(string status, bool english) => status switch
    {
        "ACTIVE" => english ? "Awaiting check-in" : "待开始",
        "CHECKED_IN" => english ? "Checked in" : "已签到",
        "IN_USE" => english ? "In use" : "使用中",
        "COMPLETED" => english ? "Completed" : "已完成",
        "CANCELLED" => english ? "Canceled" : "已取消",
        "NO_SHOW" => english ? "No-show" : "爽约",
        _ => ""
    };
}
