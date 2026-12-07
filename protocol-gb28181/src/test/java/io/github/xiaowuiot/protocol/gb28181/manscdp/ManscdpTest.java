package io.github.xiaowuiot.protocol.gb28181.manscdp;

import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManscdpTest {

    static final Charset GBK = Charset.forName("GBK");

    static String catalogPart(long sn, int sum, String... items) {
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"GB2312\"?>\r\n<Response>\r\n"
                + "<CmdType>Catalog</CmdType>\r\n<SN>" + sn + "</SN>\r\n<DeviceID>34020000001110000001</DeviceID>\r\n"
                + "<SumNum>" + sum + "</SumNum>\r\n<DeviceList Num=\"" + items.length + "\">\r\n");
        for (String i : items) {
            sb.append(i);
        }
        return sb.append("</DeviceList>\r\n</Response>\r\n").toString();
    }

    static String item(String id, String name) {
        return "<Item>\r\n<DeviceID>" + id + "</DeviceID>\r\n<Name>" + name + "</Name>\r\n"
                + "<Manufacturer>Hikvision</Manufacturer>\r\n<Model>IP Camera</Model>\r\n<Owner>Owner</Owner>\r\n"
                + "<CivilCode>3402000000</CivilCode>\r\n<Address>Address</Address>\r\n<Parental>0</Parental>\r\n"
                + "<ParentID>34020000001110000001</ParentID>\r\n<SafetyWay>0</SafetyWay>\r\n<RegisterWay>1</RegisterWay>\r\n"
                + "<Secrecy>0</Secrecy>\r\n<Status>ON</Status>\r\n<Longitude>117.2</Longitude>\r\n<Latitude>31.8</Latitude>\r\n"
                + "<Info>\r\n<PTZType>1</PTZType>\r\n</Info>\r\n</Item>\r\n";
    }

    @Test
    void catalogGb2312WithChinese() {
        byte[] body = catalogPart(17, 1, item("34020000001310000001", "车载云台")).getBytes(GBK);
        MansMessage m = MansMessage.parse(body);
        assertEquals("Response", m.rootType());
        assertEquals("Catalog", m.cmdType());
        assertEquals(17, m.sn());
        Catalog c = Catalog.of(m);
        assertEquals(1, c.sumNum);
        CatalogItem i = c.items.get(0);
        assertEquals("34020000001310000001", i.deviceId);
        assertEquals("车载云台", i.name);
        assertEquals("Hikvision", i.manufacturer);
        assertEquals(Integer.valueOf(0), i.parental);
        assertEquals(Integer.valueOf(1), i.ptzType);
        assertEquals("131", i.typeCode());
        assertTrue(i.online());
        assertEquals(117.2, i.longitude, 1e-9);
        assertEquals("1", i.fields.get("Info.PTZType"));
        assertEquals("0", i.fields.get("Secrecy"));
    }

    @Test
    void declaredGb2312ButActuallyUtf8() {
        byte[] body = catalogPart(1, 1, item("34020000001310000001", "前门")).getBytes(StandardCharsets.UTF_8);
        assertEquals("前门", Catalog.of(MansMessage.parse(body)).items.get(0).name);
    }

    @Test
    void collectorAcrossPackets() {
        Catalog.Collector col = new Catalog.Collector("34020000001110000001", 5);
        Catalog p1 = Catalog.of(MansMessage.parse(catalogPart(5, 3,
                item("34020000001310000001", "a"), item("34020000001310000002", "b")).getBytes(GBK)));
        Catalog p2 = Catalog.of(MansMessage.parse(catalogPart(5, 3, item("34020000001310000003", "c")).getBytes(GBK)));
        assertFalse(col.add(p1));
        // 重传的包不重复计数
        assertFalse(col.add(p1));
        assertEquals(2, col.received());
        assertTrue(col.add(p2));
        assertEquals(3, col.result().items.size());
    }

    @Test
    void unescapedAmpersandAndCaseInsensitiveNames() {
        String xml = "<?xml version=\"1.0\"?><Response><CmdType>DeviceInfo</CmdType><SN>2</SN>"
                + "<DeviceId>34020000001320000001</DeviceId><DeviceName>A&B</DeviceName><Result>OK</Result>"
                + "<Manufacturer>Dahua</Manufacturer><Model>SD</Model><Firmware>V2.8</Firmware><Channel>1</Channel>"
                + "</Response>";
        DeviceInfo info = DeviceInfo.of(MansMessage.parse(xml.getBytes(StandardCharsets.UTF_8)));
        assertEquals("34020000001320000001", info.deviceId);
        assertEquals("A&B", info.deviceName);
        assertEquals("V2.8", info.firmware);
        assertEquals(Integer.valueOf(1), info.channel);
        assertTrue(info.ok());
    }

    @Test
    void mobilePositionAndKeepalive() {
        String xml = "<?xml version=\"1.0\" encoding=\"GB2312\"?><Notify><CmdType>MobilePosition</CmdType><SN>8</SN>"
                + "<DeviceID>34020000001320000001</DeviceID><Time>2024-05-01T08:30:00</Time>"
                + "<Longitude>116.397128</Longitude><Latitude>39.916527</Latitude><Speed>36.5</Speed>"
                + "<Direction>90</Direction><Altitude>50</Altitude></Notify>";
        MobilePosition p = MobilePosition.of(MansMessage.parse(xml.getBytes(StandardCharsets.US_ASCII)));
        assertEquals(LocalDateTime.of(2024, 5, 1, 8, 30), p.time);
        assertEquals(116.397128, p.longitude, 1e-9);
        assertEquals(36.5, p.speed, 1e-9);
        assertEquals(90.0, p.direction, 1e-9);

        String ka = "<?xml version=\"1.0\"?><Notify><CmdType>Keepalive</CmdType><SN>1</SN>"
                + "<DeviceID>34020000001320000001</DeviceID><Status>OK</Status>"
                + "<Info><DeviceID>34020000001310000009</DeviceID></Info></Notify>";
        Keepalive k = Keepalive.of(MansMessage.parse(ka.getBytes(StandardCharsets.US_ASCII)));
        assertTrue(k.ok());
        assertEquals("34020000001310000009", k.faultDevices.get(0));
    }

    @Test
    void encodeQueries() {
        String q = new String(ManscdpXml.encode(Manscdp.catalogQuery(3, "34020000001320000001")),
                ManscdpXml.GB18030);
        assertTrue(q.startsWith("<?xml version=\"1.0\" encoding=\"GB2312\"?>"));
        assertTrue(q.contains("<Query>"));
        assertTrue(q.contains("<CmdType>Catalog</CmdType>"));
        assertTrue(q.contains("<SN>3</SN>"));
        MansMessage back = MansMessage.parse(ManscdpXml.encode(
                Manscdp.mobilePositionSubscribe(4, "34020000001320000001", 5)));
        assertEquals("MobilePosition", back.cmdType());
        assertEquals("5", back.root().childText("Interval"));
        MansMessage ptz = MansMessage.parse(ManscdpXml.encode(
                Manscdp.ptzControl(9, "34020000001310000001", PtzCmd.stop())));
        assertEquals("A50F0100000000B5", ptz.root().childText("PTZCmd"));
        assertEquals("5", ptz.root().childText("Info/ControlPriority"));
    }

    @Test
    void xxeIsRejected() {
        String xml = "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>"
                + "<Notify><CmdType>&x;</CmdType></Notify>";
        assertThrows(ManscdpException.class, () -> MansMessage.parse(xml.getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void missingCmdType() {
        assertThrows(ManscdpException.class,
                () -> MansMessage.parse("<Notify><SN>1</SN></Notify>".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void gbCode() {
        assertEquals("132", GbCode.typeCode("34020000001320000001"));
        assertEquals("3402000000", GbCode.domainOf("34020000001320000001"));
        assertNull(GbCode.typeCode("340200"));
    }
}
