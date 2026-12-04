package io.github.xiaowuiot.protocol.jt808.body;

import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.List;

import static io.github.xiaowuiot.protocol.jt808.Jt808TestSupport.channel;
import static io.github.xiaowuiot.protocol.jt808.Jt808TestSupport.encodeHex;
import static io.github.xiaowuiot.protocol.jt808.Jt808TestSupport.readMessages;
import static io.github.xiaowuiot.protocol.jt808.Jt808TestSupport.writeHex;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 2019 版区域、路线的新增字段（夜间最高速度、名称），以及 0x0608 查询应答里多个区域 / 路线的解析。
 */
class Area2019Test {

    private static final int GBK_LEN_NAN_SHAN = "南山区".getBytes(Charset.forName("GBK")).length;

    @Test
    void circleNameAndNightSpeedOnlyIn2019() {
        CircleArea.Item it = new CircleArea.Item(7, CircleArea.ATTR_SPEED_LIMIT | CircleArea.ATTR_ENTER_TO_PLATFORM,
                22.543096, 114.057865, 300, null, null, 60, 10, 40, "南山区");
        CircleArea body = new CircleArea(CircleArea.SET_APPEND, Arrays.asList(it, CircleArea.Item.simple(8, 22.5, 114.0, 100)));

        Jt808Message m19 = roundTrip(Jt808Version.V2019, MessageId.SET_CIRCLE_AREA, body);
        CircleArea back = m19.getBody();
        CircleArea.Item b0 = back.getItems().get(0);
        assertEquals(40, b0.nightMaxSpeed);
        assertEquals("南山区", b0.name);
        assertEquals("南山区", b0.name());
        assertEquals(60, b0.maxSpeed);
        // 第二项没有限速：没有夜间限速字段，名称长度为 0
        assertEquals(0, back.getItems().get(1).nightMaxSpeed);
        assertEquals("", back.getItems().get(1).name);

        Jt808Message m13 = roundTrip(Jt808Version.V2013, MessageId.SET_CIRCLE_AREA, body);
        CircleArea back13 = m13.getBody();
        assertNull(back13.getItems().get(0).name);
        assertEquals(0, back13.getItems().get(0).nightMaxSpeed);
        // 2019 多出：第一项 夜间限速 2 + 名称长度 2 + 名称；第二项 名称长度 2
        assertEquals(m13.getHeader().getBodyLength() + 2 + 2 + GBK_LEN_NAN_SHAN + 2, m19.getHeader().getBodyLength());
    }

    @Test
    void rectangleNameAndNightSpeed() {
        RectangleArea.Item it = new RectangleArea.Item(3, Area.ATTR_SPEED_LIMIT | Area.ATTR_EXIT_TO_PLATFORM,
                22.55, 114.05, 22.53, 114.07, new Area.Limits(null, null, 30, 10), 20, "园区");
        RectangleArea back = roundTrip(Jt808Version.V2019, MessageId.SET_RECTANGLE_AREA,
                new RectangleArea(0, Arrays.asList(it))).getBody();
        RectangleArea.Item b = back.getItems().get(0);
        assertEquals(20, b.nightMaxSpeed);
        assertEquals("园区", b.name);
        assertEquals(30, b.maxSpeed());

        RectangleArea back13 = roundTrip(Jt808Version.V2013, MessageId.SET_RECTANGLE_AREA,
                new RectangleArea(0, Arrays.asList(it))).getBody();
        assertNull(back13.getItems().get(0).name);
    }

    @Test
    void polygonNameAndNightSpeed() {
        PolygonArea p = polygon(5, "停车场");
        PolygonArea back = roundTrip(Jt808Version.V2019, MessageId.SET_POLYGON_AREA, p).getBody();
        assertEquals("停车场", back.name());
        assertEquals(25, back.nightMaxSpeed());
        assertEquals(3, back.getPoints().size());

        PolygonArea back13 = roundTrip(Jt808Version.V2013, MessageId.SET_POLYGON_AREA, p).getBody();
        assertNull(back13.name());
        assertEquals(0, back13.nightMaxSpeed());
    }

    @Test
    void routeNameAndSegmentNightSpeed() {
        Route r = route(9, "1 号线");
        Route back = roundTrip(Jt808Version.V2019, MessageId.SET_ROUTE, r).getBody();
        assertEquals("1 号线", back.getName());
        assertEquals(30, back.getPoints().get(0).nightMaxSpeed);
        // 第二个拐点没有限速，没有夜间限速字段
        assertEquals(0, back.getPoints().get(1).nightMaxSpeed);
        assertEquals(60, back.getPoints().get(0).maxSpeed);

        Route back13 = roundTrip(Jt808Version.V2013, MessageId.SET_ROUTE, r).getBody();
        assertNull(back13.getName());
        assertEquals(0, back13.getPoints().get(0).nightMaxSpeed);
    }

    @Test
    void queryResponseParsesAllPolygons() {
        AreaQuery.Response resp = roundTrip(Jt808Version.V2019, MessageId.AREA_QUERY_RESPONSE,
                new AreaQuery.Response(AreaQuery.POLYGON, 3, Arrays.asList(polygon(1, "A"), polygon(2, "B"), polygon(3, "C"))))
                .getBody();
        assertEquals(3, resp.getItems().size());
        List<Area> areas = resp.getAreas();
        assertEquals(3, areas.size());
        assertEquals(Arrays.asList(1L, 2L, 3L), Arrays.asList(areas.get(0).id(), areas.get(1).id(), areas.get(2).id()));
        assertEquals("C", areas.get(2).name());
        // 旧接口仍然是第一个
        assertInstanceOf(PolygonArea.class, resp.getData());
        assertEquals(1L, ((PolygonArea) resp.getData()).id());
    }

    @Test
    void queryResponseParsesAllRoutes() {
        AreaQuery.Response resp = roundTrip(Jt808Version.V2019, MessageId.AREA_QUERY_RESPONSE,
                new AreaQuery.Response(AreaQuery.ROUTE, 2, Arrays.asList(route(11, "去程"), route(12, "回程")))).getBody();
        assertEquals(2, resp.getRoutes().size());
        assertEquals(12L, resp.getRoutes().get(1).getId());
        assertEquals("回程", resp.getRoutes().get(1).getName());
        assertEquals(0, resp.getAreas().size());
    }

    @Test
    void queryResponseCirclesInOneOrSeveralBodies() {
        CircleArea two = new CircleArea(0, Arrays.asList(CircleArea.Item.simple(1, 22.5, 114.0, 100),
                CircleArea.Item.simple(2, 22.6, 114.1, 100)));
        CircleArea one = new CircleArea(0, Arrays.asList(CircleArea.Item.simple(3, 22.7, 114.2, 100)));
        AreaQuery.Response resp = roundTrip(Jt808Version.V2019, MessageId.AREA_QUERY_RESPONSE,
                new AreaQuery.Response(AreaQuery.CIRCLE, 3, Arrays.asList(two, one))).getBody();
        assertEquals(2, resp.getItems().size());
        assertEquals(3, resp.getAreas().size());
        assertEquals(3L, resp.getAreas().get(2).id());

        // 全部放在一个消息体里
        AreaQuery.Response single = roundTrip(Jt808Version.V2019, MessageId.AREA_QUERY_RESPONSE,
                new AreaQuery.Response(AreaQuery.CIRCLE, 2, Arrays.asList(two))).getBody();
        assertEquals(1, single.getItems().size());
        assertEquals(2, single.getAreas().size());
    }

    @Test
    void queryResponseKeepsRawBytesWhenMalformed() {
        AreaQuery.Response resp = roundTrip(Jt808Version.V2019, MessageId.AREA_QUERY_RESPONSE,
                new AreaQuery.Response(AreaQuery.POLYGON, 2, new byte[]{1, 2, 3})).getBody();
        assertArrayEquals(new byte[]{1, 2, 3}, (byte[]) resp.getData());
        assertEquals(0, resp.getItems().size());
    }

    private static PolygonArea polygon(long id, String name) {
        return new PolygonArea(id, Area.ATTR_SPEED_LIMIT | Area.ATTR_ENTER_TO_PLATFORM, new Area.Limits(null, null, 50, 5),
                Arrays.asList(new PolygonArea.Point(22.50, 114.00), new PolygonArea.Point(22.50, 114.03),
                        new PolygonArea.Point(22.53, 114.03)), 25, name);
    }

    private static Route route(long id, String name) {
        return new Route(id, Route.ATTR_ENTER_TO_PLATFORM, null, null, Arrays.asList(
                new Route.Point(1, 101, 22.54, 114.05, 40, Route.SEG_SPEED_LIMIT, 0, 0, 60, 5, 30),
                new Route.Point(2, 102, 22.54, 114.06, 40, 0, 0, 0, 0, 0)), name);
    }

    private static Jt808Message roundTrip(Jt808Version version, int msgId, Jt808Body body) {
        String phone = version == Jt808Version.V2019 ? "13800138000" : "013800138000";
        EmbeddedChannel ch = channel();
        writeHex(ch, encodeHex(new Jt808Message(Jt808Header.of(version, phone, msgId, 1), body)));
        return readMessages(ch).get(0);
    }
}
