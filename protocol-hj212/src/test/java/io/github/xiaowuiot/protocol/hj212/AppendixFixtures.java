package io.github.xiaowuiot.protocol.hj212;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 读 src/test/resources/hj212 下的附录夹具。格式见夹具文件头部的注释
 */
final class AppendixFixtures {

    private AppendixFixtures() {
    }

    /**
     * 附录 C 的一条报文
     */
    static final class Row {
        final String version;
        final String table;
        final int seq;
        /** P2D 上位机发给现场机，D2P 现场机发给上位机 */
        final String direction;
        final String note;
        final String raw;
        final String norm;
        final Set<String> anomalies;
        final int length;
        final int crc;

        Row(String version, String[] c) {
            this.version = version;
            this.table = c[0];
            this.seq = Integer.parseInt(c[1]);
            this.direction = c[2];
            this.note = c[3];
            this.raw = c[4];
            this.norm = c[5];
            this.anomalies = c[6].isEmpty() ? Collections.<String>emptySet()
                    : new LinkedHashSet<>(Arrays.asList(c[6].split(",")));
            this.length = Integer.parseInt(c[7]);
            this.crc = Integer.parseInt(c[8], 16);
        }

        boolean fromDevice() {
            return "D2P".equals(direction);
        }

        /** 不经过解析器，直接从原文字符串里取包头字段，给断言做对照 */
        String header(String key) {
            String head = raw.substring(0, raw.indexOf("CP=&&"));
            for (String kv : head.split("[;,]")) {
                int eq = kv.indexOf('=');
                if (eq > 0 && kv.substring(0, eq).trim().equals(key)) {
                    return kv.substring(eq + 1).trim();
                }
            }
            int at = head.indexOf(key + "=");
            if (at >= 0) {
                // 2017 C.19 的 Flag=5CP=&& 这种：Flag 的值一直到 CP 前面
                return head.substring(at + key.length() + 1).replaceAll("[;,].*$", "").trim();
            }
            return null;
        }

        @Override
        public String toString() {
            return version + " " + table + "#" + seq + " " + direction + " " + note;
        }
    }

    static List<Row> appendixC(String version) {
        List<Row> rows = new ArrayList<>();
        for (String line : lines("hj212/appendix-c-" + version + ".txt")) {
            String[] c = line.split("\\|", -1);
            if (c.length != 9) {
                throw new IllegalStateException("夹具列数不对：" + line);
            }
            rows.add(new Row(version, c));
        }
        return rows;
    }

    /**
     * 同一张表的报文，按表号分组，保持原文顺序
     */
    static Map<String, List<Row>> byTable(String version) {
        Map<String, List<Row>> m = new LinkedHashMap<>();
        for (Row r : appendixC(version)) {
            m.computeIfAbsent(r.table, k -> new ArrayList<>()).add(r);
        }
        return m;
    }

    static Map<String, String> appendixA() {
        Map<String, String> m = new LinkedHashMap<>();
        for (String line : lines("hj212/appendix-a.txt")) {
            int bar = line.indexOf('|');
            m.put(line.substring(0, bar), line.substring(bar + 1));
        }
        return m;
    }

    static byte[] hexBytes(String spaced) {
        String[] parts = spaced.trim().split("\\s+");
        byte[] b = new byte[parts.length];
        for (int i = 0; i < parts.length; i++) {
            b[i] = (byte) Integer.parseInt(parts[i], 16);
        }
        return b;
    }

    /**
     * 照附录 A.1 的 C 代码逐行翻写的 CRC16，不调用库，用来和库的结果互相核对
     */
    static int crcA1(byte[] puchMsg) {
        int i, j, crcReg, check;
        crcReg = 0xFFFF;
        for (i = 0; i < puchMsg.length; i++) {
            crcReg = (crcReg >> 8) ^ (puchMsg[i] & 0xFF);
            for (j = 0; j < 8; j++) {
                check = crcReg & 0x0001;
                crcReg >>= 1;
                if (check == 0x0001) {
                    crcReg ^= 0xA001;
                }
            }
        }
        return crcReg;
    }

    private static List<String> lines(String resource) {
        InputStream in = AppendixFixtures.class.getClassLoader().getResourceAsStream(resource);
        if (in == null) {
            throw new IllegalStateException("找不到夹具 " + resource);
        }
        List<String> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.isEmpty() && !line.startsWith("#")) {
                    out.add(line);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }
}
