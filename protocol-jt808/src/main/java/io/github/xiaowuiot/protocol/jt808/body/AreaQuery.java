package io.github.xiaowuiot.protocol.jt808.body;

import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 查询区域或线路数据（2019 版新增）：平台用 0x8608 查询终端里存了哪些围栏，终端用 0x0608 应答。
 * <p>
 * 查询类型：1 圆形，2 矩形，3 多边形，4 路线。
 */
public final class AreaQuery {

    public static final int CIRCLE = 1;
    public static final int RECTANGLE = 2;
    public static final int POLYGON = 3;
    public static final int ROUTE = 4;

    private AreaQuery() {
    }

    /**
     * 0x8608：查询类型 BYTE | 要查询的 ID 数量 DWORD（0 表示查询全部）| ID DWORD × 数量
     */
    public static final class Request implements Jt808Body {
        private final int type;
        private final List<Long> ids;

        public Request(int type, List<Long> ids) {
            this.type = type;
            this.ids = ids;
        }

        public static Request decode(ByteBuf b, Jt808Header h) {
            int type = b.readUnsignedByte();
            long n = b.readUnsignedInt();
            List<Long> ids = new ArrayList<>();
            for (long i = 0; i < n && b.readableBytes() >= 4; i++) {
                ids.add(b.readUnsignedInt());
            }
            return new Request(type, ids);
        }

        @Override
        public void encode(ByteBuf out, Jt808Header h) {
            out.writeByte(type);
            out.writeInt(ids.size());
            for (Long id : ids) {
                out.writeInt((int) id.longValue());
            }
        }

        public int getType() {
            return type;
        }

        public List<Long> getIds() {
            return Collections.unmodifiableList(ids);
        }

        @Override
        public String toString() {
            return "AreaQuery{type=" + type + ", ids=" + ids + '}';
        }
    }

    /**
     * 0x0608：查询类型 BYTE | 数量 DWORD | 区域或线路数据。
     * <p>
     * 数据部分的格式和设置区域 0x8600 / 0x8602 / 0x8604、设置路线 0x8606 的消息体一样，按查询类型交给对应的解码器解析。
     * 多边形、路线一条消息体只有一个，数量是几就连着几个；圆形、矩形的消息体自带区域总数，
     * 厂家有的把全部区域放进一个消息体，有的每个区域一个消息体，两种都按"已解析的区域数达到数量或数据读完"为止。
     * 解析失败（厂家实现和标准对不上）时保留原始字节。
     */
    public static final class Response implements Jt808Body {
        private final int type;
        private final long count;
        private final Object data;
        private final List<Object> items;

        public Response(int type, long count, Object data) {
            this.type = type;
            this.count = count;
            this.data = data;
            this.items = data instanceof Jt808Body ? Collections.singletonList(data) : Collections.emptyList();
        }

        /**
         * @param items {@link CircleArea} / {@link RectangleArea} / {@link PolygonArea} / {@link Route}，按查询类型
         */
        public Response(int type, long count, List<?> items) {
            this.type = type;
            this.count = count;
            this.items = items == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<Object>(items));
            this.data = this.items.isEmpty() ? null : this.items.get(0);
        }

        public static Response decode(ByteBuf b, Jt808Header h) {
            int type = b.readUnsignedByte();
            long count = b.readUnsignedInt();
            int start = b.readerIndex();
            if (type < CIRCLE || type > ROUTE) {
                return new Response(type, count, ByteBufUtil.getBytes(b));
            }
            List<Object> items = new ArrayList<>();
            try {
                long parsed = 0;
                while (parsed < count && b.isReadable()) {
                    Object o = decodeData(type, b, h);
                    items.add(o);
                    parsed += areaCount(o);
                }
            } catch (RuntimeException e) {
                return new Response(type, count, ByteBufUtil.getBytes(b.readerIndex(start)));
            }
            return new Response(type, count, items);
        }

        /**
         * 一个消息体里有几个区域：圆形、矩形看区域总数（至少算 1，防止空消息体死循环），多边形、路线是 1
         */
        private static long areaCount(Object o) {
            if (o instanceof CircleArea) {
                return Math.max(1, ((CircleArea) o).getItems().size());
            }
            if (o instanceof RectangleArea) {
                return Math.max(1, ((RectangleArea) o).getItems().size());
            }
            return 1;
        }

        private static Object decodeData(int type, ByteBuf b, Jt808Header h) {
            switch (type) {
                case CIRCLE:
                    return CircleArea.decode(b, h);
                case RECTANGLE:
                    return RectangleArea.decode(b, h);
                case POLYGON:
                    return PolygonArea.decode(b, h);
                case ROUTE:
                    return Route.decode(b, h);
                default:
                    return ByteBufUtil.getBytes(b);
            }
        }

        @Override
        public void encode(ByteBuf out, Jt808Header h) {
            out.writeByte(type);
            out.writeInt((int) count);
            if (!items.isEmpty()) {
                for (Object o : items) {
                    ((Jt808Body) o).encode(out, h);
                }
            } else if (data instanceof byte[]) {
                out.writeBytes((byte[]) data);
            }
        }

        public int getType() {
            return type;
        }

        public long getCount() {
            return count;
        }

        /**
         * 解析成功时是第一个 {@link CircleArea} 等对象，否则是原始 byte[]。有多个多边形、路线时用 {@link #getItems()}
         */
        public Object getData() {
            return data;
        }

        /**
         * 解析出的全部消息体（{@link CircleArea} / {@link RectangleArea} / {@link PolygonArea} / {@link Route}），
         * 解析失败时为空，原始字节在 {@link #getData()}
         */
        public List<Object> getItems() {
            return items;
        }

        /**
         * 全部区域，展开圆形、矩形消息体里的区域项。查询类型是路线时为空
         */
        public List<Area> getAreas() {
            List<Area> list = new ArrayList<>();
            for (Object o : items) {
                if (o instanceof CircleArea) {
                    list.addAll(((CircleArea) o).getItems());
                } else if (o instanceof RectangleArea) {
                    list.addAll(((RectangleArea) o).getItems());
                } else if (o instanceof Area) {
                    list.add((Area) o);
                }
            }
            return list;
        }

        /**
         * 全部路线。查询类型不是路线时为空
         */
        public List<Route> getRoutes() {
            List<Route> list = new ArrayList<>();
            for (Object o : items) {
                if (o instanceof Route) {
                    list.add((Route) o);
                }
            }
            return list;
        }

        @Override
        public String toString() {
            return "AreaQueryResponse{type=" + type + ", count=" + count + ", data="
                    + (items.size() > 1 ? items : data) + '}';
        }
    }
}
