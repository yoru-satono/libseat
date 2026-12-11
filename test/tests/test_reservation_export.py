import re
from datetime import datetime
from io import BytesIO
from xml.etree import ElementTree as ET
from zipfile import ZipFile
from zoneinfo import ZoneInfo

from http_contract import OTHER_STUDENT_ID, STUDENT_ID, bearer, login, result


EXCEL_CONTENT_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
XML_NS = {"s": "http://schemas.openxmlformats.org/spreadsheetml/2006/main"}
ENGLISH_HEADERS = [
    "No.", "Library", "Seat number", "Floor", "Area", "Reservation date", "Start time", "End time",
    "Duration (minutes)", "Status", "Check-in time", "Cancellation time", "Cancellation reason", "Created at", "Completed at",
]
CHINESE_HEADERS = [
    "序号", "图书馆", "座位号", "楼层", "区域", "预约日期", "开始时间", "结束时间", "时长（分钟）",
    "状态", "签到时间", "取消时间", "取消原因", "创建时间", "完成时间",
]


def download(client, route, params, user="S202401001", language="en-US"):
    headers = bearer(login(client, user)["accessToken"]) | {"Accept-Language": language}
    return client.get(route, headers=headers, params=params, timeout=60)


def workbook(response, *, admin=False):
    assert response.status_code == 200
    assert response.headers["content-type"] == EXCEL_CONTENT_TYPE, response.text[:500]
    name = f"reservations{'-admin' if admin else ''}-{datetime.now(ZoneInfo('Asia/Shanghai')).date()}.xlsx"
    disposition = response.headers["content-disposition"]
    assert disposition.startswith("attachment;")
    assert re.search(r'filename="?'+re.escape(name)+r'"?(?:;|$)', disposition)
    with ZipFile(BytesIO(response.content)) as archive:
        book = ET.fromstring(archive.read("xl/workbook.xml"))
        [sheet] = book.findall("s:sheets/s:sheet", XML_NS)
        sheet_xml = ET.fromstring(archive.read("xl/worksheets/sheet1.xml"))
        pane = sheet_xml.find("s:sheetViews/s:sheetView/s:pane", XML_NS)
        assert pane is not None and pane.get("state") == "frozen" and pane.get("topLeftCell") == "A2"

        def text(element):
            return "".join(node.text or "" for node in element.findall(".//s:t", XML_NS))

        shared = []
        if "xl/sharedStrings.xml" in archive.namelist():
            strings = ET.fromstring(archive.read("xl/sharedStrings.xml"))
            shared = [text(entry) for entry in strings.findall("s:si", XML_NS)]

        def cell_value(cell):
            kind = cell.get("t", "n")
            assert cell.find("s:f", XML_NS) is None
            if kind == "inlineStr":
                return text(cell)
            value = cell.findtext("s:v", namespaces=XML_NS)
            if kind == "s":
                return shared[int(value)]
            assert kind == "n"
            return float(value)

        rows = [[cell_value(cell) for cell in row.findall("s:c", XML_NS)]
                for row in sheet_xml.findall("s:sheetData/s:row", XML_NS)]
        return sheet.get("name"), rows


def test_export_filter_isolation_columns_and_types(client, contract_db, catalog):
    library, seat, other_seat, _ = catalog
    date = "2040-01-01"
    params = {"dateFrom": date, "dateTo": date, "status": "CANCELLED"}
    personal_route = "/reservations/export"
    admin_route = "/admin/reservations/export"
    result(client.get(personal_route), "A0100")
    result(download(client, admin_route, params), "A0301")
    result(download(client, personal_route, params | {"status": "UNKNOWN"}), "A0402")
    result(download(client, admin_route, params | {"userId": "bad"}, user="A000001"), "A0402")
    assert workbook(download(client, personal_route, params, language="zh-CN")) == ("预约记录", [CHINESE_HEADERS])
    assert workbook(download(client, admin_route, params, user="A000001"), admin=True) == (
        "Reservations", [[ENGLISH_HEADERS[0], "Student or staff ID", "Name", *ENGLISH_HEADERS[1:]]],
    )
    contract_db(f"""
        INSERT INTO reservations (user_id, seat_id, date, start_time, end_time, status, checkin_at,
            cancelled_at, completed_at, created_at, cancel_reason, cancel_reason_type)
        VALUES
            ('{STUDENT_ID}', '{seat}', '{date}', '08:30', '09:47', 'CANCELLED', '2040-01-01 01:04:05Z',
             '2040-01-01 01:05:06Z', '2040-01-01 01:07:08Z', '2040-01-01 00:01:02Z', 'Legacy text', 'ADMIN'),
            ('{OTHER_STUDENT_ID}', '{other_seat}', '{date}', '10:30', '11:30', 'CANCELLED', NULL,
             NULL, NULL, '2040-01-01 00:01:01Z', '=1+1' || chr(1), 'USER'),
            ('{STUDENT_ID}', '{seat}', '{date}', '10:30', '11:30', 'ACTIVE', NULL,
             NULL, NULL, '2040-01-01 00:01:00Z', NULL, NULL),
            ('{STUDENT_ID}', '{seat}', '2040-01-02', '08:30', '09:30', 'CANCELLED', NULL,
             NULL, NULL, '2040-01-01 00:00:59Z', NULL, NULL);
    """)
    response = download(client, personal_route, params | {"userId": OTHER_STUDENT_ID})
    expected = [
        1, "Contract Library", "R-001", 1, "Quiet area", date, "08:30", "09:47", 77, "Canceled",
        "2040-01-01 01:04", "2040-01-01 01:05", "Canceled by an administrator", "2040-01-01 00:01", "2040-01-01 01:07",
    ]
    assert workbook(response) == ("Reservations", [ENGLISH_HEADERS, expected])
    response = download(client, admin_route, params | {"userId": OTHER_STUDENT_ID}, user="A000001", language="zh-CN")
    name, rows = workbook(response, admin=True)
    assert name == "预约记录" and rows[0] == [CHINESE_HEADERS[0], "学号/工号", "姓名", *CHINESE_HEADERS[1:]]
    student_name = contract_db(f"SELECT real_name FROM users WHERE user_id = '{OTHER_STUDENT_ID}';")
    assert rows[1:] == [[1, "S202401002", student_name, "Contract Library", "R-002", 2, "研讨区",
                        date, "10:30", "11:30", 60, "已取消", "", "", "=1+1?", "2040-01-01 00:01", ""]]
    _, rows = workbook(download(client, admin_route, params, user="A000001"), admin=True)
    assert [row[1] for row in rows[1:]] == ["S202401001", "S202401002"]
    assert rows[1][3:] == expected[1:]


def test_export_limits_at_5000_and_5001(client, contract_db, catalog):
    _, seat, _, _ = catalog
    date = "2040-02-01"
    params = {"dateFrom": date, "dateTo": date, "status": "COMPLETED"}
    personal = "/reservations/export"
    admin = "/admin/reservations/export"
    contract_db(f"""
        INSERT INTO reservations (user_id, seat_id, date, start_time, end_time, status, created_at)
        SELECT '{STUDENT_ID}', '{seat}', '{date}', '08:00', '09:00', 'COMPLETED', now() + n * interval '1 second'
        FROM generate_series(1, 5000) n;
    """)
    for route, user in [(personal, "S202401001"), (admin, "A000001")]:
        _, rows = workbook(download(client, route, params, user), admin=route == admin)
        assert len(rows) == 5001
        assert rows[-1][0] == 5000 and len(rows[-1]) == (17 if route == admin else 15)

    contract_db(f"""
        INSERT INTO reservations (user_id, seat_id, date, start_time, end_time, status)
        VALUES ('{OTHER_STUDENT_ID}', '{seat}', '{date}', '08:00', '09:00', 'COMPLETED');
    """)
    response = download(client, admin, params, user="A000001", language="zh-CN")
    assert result(response, "A0420")["message"] == "导出数据量超过上限（5000条）"
    _, rows = workbook(download(client, personal, params))
    assert len(rows) == 5001
    _, rows = workbook(download(client, admin, params | {"userId": OTHER_STUDENT_ID}, user="A000001"), admin=True)
    assert len(rows) == 2

    contract_db(f"UPDATE reservations SET user_id = '{STUDENT_ID}' WHERE seat_id = '{seat}' AND user_id = '{OTHER_STUDENT_ID}';")
    response = download(client, personal, params)
    assert result(response, "A0420")["message"] == "Export limit exceeded (5,000 records)"
    assert "content-disposition" not in response.headers
