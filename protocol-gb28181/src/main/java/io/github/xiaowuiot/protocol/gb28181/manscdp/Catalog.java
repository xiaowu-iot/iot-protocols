package io.github.xiaowuiot.protocol.gb28181.manscdp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 目录查询应答（或目录订阅的通知）。设备通道多时分成多个 MESSAGE 发，每包带 SumNum（总数）和本包的 DeviceList。
 * 用 {@link Collector} 把同一个 SN 的各包汇总起来。
 */
public final class Catalog {

    public final String deviceId;
    public final long sn;
    /** 总数 */
    public final int sumNum;
    /** 本包的条目 */
    public final List<CatalogItem> items;

    private Catalog(String deviceId, long sn, int sumNum, List<CatalogItem> items) {
        this.deviceId = deviceId;
        this.sn = sn;
        this.sumNum = sumNum;
        this.items = Collections.unmodifiableList(items);
    }

    public static Catalog of(MansMessage m) {
        Integer sum = m.root().childInt("SumNum");
        List<CatalogItem> items = new ArrayList<>();
        XmlNode list = m.root().child("DeviceList");
        if (list != null) {
            for (XmlNode item : list.children("Item")) {
                CatalogItem ci = new CatalogItem(item);
                if (ci.deviceId != null) {
                    items.add(ci);
                }
            }
        }
        return new Catalog(m.deviceId(), m.sn(), sum == null ? items.size() : sum, items);
    }

    /**
     * 分包汇总：同一个设备、同一个 SN 的各包放一起，按 DeviceID 去重（重传的包不重复计数），收齐 SumNum 条算完成。
     * 不是线程安全的，同一设备的报文由调用方保证串行。
     */
    public static final class Collector {

        private final String deviceId;
        private final long sn;
        private final Map<String, CatalogItem> items = new LinkedHashMap<>();
        private int sumNum = -1;

        public Collector(String deviceId, long sn) {
            this.deviceId = deviceId;
            this.sn = sn;
        }

        /** 加一包，返回是否已收齐。 */
        public boolean add(Catalog part) {
            sumNum = Math.max(sumNum, part.sumNum);
            for (CatalogItem i : part.items) {
                items.put(i.deviceId, i);
            }
            return complete();
        }

        public boolean complete() {
            return sumNum >= 0 && items.size() >= sumNum;
        }

        public int sumNum() {
            return sumNum;
        }

        public int received() {
            return items.size();
        }

        public String deviceId() {
            return deviceId;
        }

        public long sn() {
            return sn;
        }

        /** 目前收到的全部条目（超时没收齐时也可以用这些） */
        public Catalog result() {
            return new Catalog(deviceId, sn, Math.max(sumNum, 0), new ArrayList<>(items.values()));
        }
    }
}
