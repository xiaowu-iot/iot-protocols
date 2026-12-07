package io.github.xiaowuiot.protocol.gb28181.manscdp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 精简的 XML 元素树：名字、文本、子元素（不保留属性以外的东西）。比 DOM 轻，构造后不再修改，可以跨线程共享。
 * <p>
 * MANSCDP 里一个元素要么有文本、要么有子元素，按名字取子元素的文本就够用了。
 */
public final class XmlNode {

    private final String name;
    private final String text;
    private final Map<String, String> attributes;
    private final List<XmlNode> children;

    public XmlNode(String name, String text, Map<String, String> attributes, List<XmlNode> children) {
        this.name = name;
        this.text = text == null ? "" : text;
        this.attributes = attributes == null ? Collections.<String, String>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
        this.children = children == null ? Collections.<XmlNode>emptyList()
                : Collections.unmodifiableList(new ArrayList<>(children));
    }

    public static XmlNode text(String name, Object text) {
        return new XmlNode(name, text == null ? "" : String.valueOf(text), null, null);
    }

    public static XmlNode of(String name, XmlNode... children) {
        List<XmlNode> list = new ArrayList<>();
        for (XmlNode c : children) {
            if (c != null) {
                list.add(c);
            }
        }
        return new XmlNode(name, null, null, list);
    }

    public String name() {
        return name;
    }

    /** 去掉首尾空白的文本 */
    public String text() {
        return text;
    }

    public String attribute(String name) {
        return attributes.get(name);
    }

    public Map<String, String> attributes() {
        return attributes;
    }

    public List<XmlNode> children() {
        return children;
    }

    /** 第一个同名子元素（名字不区分大小写：设备写成 DeviceId、deviceID 的都有），没有返回 null。 */
    public XmlNode child(String name) {
        for (XmlNode c : children) {
            if (c.name.equalsIgnoreCase(name)) {
                return c;
            }
        }
        return null;
    }

    public List<XmlNode> children(String name) {
        List<XmlNode> out = new ArrayList<>();
        for (XmlNode c : children) {
            if (c.name.equalsIgnoreCase(name)) {
                out.add(c);
            }
        }
        return out;
    }

    /** 子元素的文本，没有或为空返回 null。支持用 / 写路径，比如 {@code Info/PTZType}。 */
    public String childText(String path) {
        XmlNode n = this;
        for (String part : path.split("/")) {
            n = n.child(part);
            if (n == null) {
                return null;
            }
        }
        return n.text.isEmpty() ? null : n.text;
    }

    public Integer childInt(String path) {
        String v = childText(path);
        if (v == null) {
            return null;
        }
        try {
            return Integer.valueOf(v.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public Double childDouble(String path) {
        String v = childText(path);
        if (v == null) {
            return null;
        }
        try {
            return Double.valueOf(v.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 把叶子元素平铺成「路径 → 文本」，嵌套的用 . 连接（{@code Info.PTZType}）。同名叶子只取第一个。
     * 目录项的字段两版标准有增减，平铺后全部保留，不认识的字段也不丢。
     */
    public Map<String, String> flatten() {
        Map<String, String> out = new LinkedHashMap<>();
        flatten("", this, out);
        return out;
    }

    private static void flatten(String prefix, XmlNode node, Map<String, String> out) {
        for (XmlNode c : node.children) {
            String key = prefix.isEmpty() ? c.name : prefix + "." + c.name;
            if (c.children.isEmpty()) {
                if (!out.containsKey(key)) {
                    out.put(key, c.text);
                }
            } else {
                flatten(key, c, out);
            }
        }
    }

    @Override
    public String toString() {
        return ManscdpXml.toXml(this);
    }
}
