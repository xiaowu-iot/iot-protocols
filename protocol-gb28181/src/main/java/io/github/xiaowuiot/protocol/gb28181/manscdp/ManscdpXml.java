package io.github.xiaowuiot.protocol.gb28181.manscdp;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MANSCDP XML 的解码和编码。
 * <p>
 * 设备的 XML 质量参差不齐，解码时做了几层兜底：
 * <ul>
 *   <li>字符集：先按 UTF-8 严格解，不是合法 UTF-8 再按 XML 声明解（GB2312 / GBK 一律按超集 GB18030）——
 *       声明 GB2312、实际发 UTF-8 的设备很常见；</li>
 *   <li>文本里没转义的 &amp; 自动补成 &amp;amp;；</li>
 *   <li>禁用 DTD 和外部实体，防 XXE。</li>
 * </ul>
 * 编码时默认声明 GB2312、按 GB18030 编码（纯 ASCII 内容两者相同；平台下发的内容基本都是 ASCII）。
 */
public final class ManscdpXml {

    public static final Charset GB18030 = Charset.forName("GB18030");
    public static final String CONTENT_TYPE = "Application/MANSCDP+xml";

    private static final Pattern DECLARATION = Pattern.compile("^\\s*<\\?xml[^>]*\\?>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENCODING = Pattern.compile("encoding\\s*=\\s*[\"']([A-Za-z0-9_\\-]+)[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BARE_AMP = Pattern.compile("&(?!(?:[A-Za-z]+|#\\d+|#x[0-9A-Fa-f]+);)");

    private static final ThreadLocal<DocumentBuilder> BUILDER = new ThreadLocal<DocumentBuilder>() {
        @Override
        protected DocumentBuilder initialValue() {
            try {
                DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
                f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                f.setFeature("http://xml.org/sax/features/external-general-entities", false);
                f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
                f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
                f.setXIncludeAware(false);
                f.setExpandEntityReferences(false);
                f.setNamespaceAware(false);
                return f.newDocumentBuilder();
            } catch (ParserConfigurationException e) {
                throw new IllegalStateException(e);
            }
        }
    };

    private ManscdpXml() {
    }

    /** 按 XML 声明把正文解成字符串（去掉声明）。 */
    public static String decodeText(byte[] body) {
        String head = new String(body, 0, Math.min(body.length, 128), StandardCharsets.ISO_8859_1);
        Matcher m = ENCODING.matcher(head);
        Charset declared = StandardCharsets.UTF_8;
        if (m.find()) {
            declared = charset(m.group(1));
        }
        // GB18030 几乎能解任何字节序列，没法靠解码失败发现「声明 GB2312、实际 UTF-8」；
        // 反过来，含中文的 GBK 文本几乎不可能恰好是合法 UTF-8。所以先严格按 UTF-8 解，失败再按声明的字符集
        String text = strictDecode(body, StandardCharsets.UTF_8);
        if (text == null && !declared.equals(StandardCharsets.UTF_8)) {
            text = strictDecode(body, declared);
        }
        if (text == null) {
            text = strictDecode(body, GB18030);
        }
        if (text == null) {
            text = new String(body, declared);
        }
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        return DECLARATION.matcher(text).replaceFirst("");
    }

    public static XmlNode parse(byte[] body) {
        return parse(decodeText(body));
    }

    public static XmlNode parse(String xml) {
        String fixed = BARE_AMP.matcher(DECLARATION.matcher(xml).replaceFirst("").trim()).replaceAll("&amp;");
        DocumentBuilder builder = BUILDER.get();
        try {
            Document doc = builder.parse(new InputSource(new StringReader(fixed)));
            return convert(doc.getDocumentElement());
        } catch (SAXException | IOException e) {
            throw new ManscdpException("XML 解析失败：" + e.getMessage());
        } finally {
            builder.reset();
        }
    }

    private static XmlNode convert(Element e) {
        List<XmlNode> children = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        NodeList nodes = e.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node n = nodes.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE) {
                children.add(convert((Element) n));
            } else if (n.getNodeType() == Node.TEXT_NODE || n.getNodeType() == Node.CDATA_SECTION_NODE) {
                text.append(n.getNodeValue());
            }
        }
        Map<String, String> attrs = new LinkedHashMap<>();
        NamedNodeMap am = e.getAttributes();
        for (int i = 0; i < am.getLength(); i++) {
            attrs.put(am.item(i).getNodeName(), am.item(i).getNodeValue());
        }
        return new XmlNode(e.getTagName(), text.toString().trim(), attrs, children);
    }

    /** 编码成带声明的 XML 字节。 */
    public static byte[] encode(XmlNode root, String declaredCharset) {
        String cs = declaredCharset == null ? "GB2312" : declaredCharset;
        String xml = "<?xml version=\"1.0\" encoding=\"" + cs + "\"?>\r\n" + toXml(root);
        return xml.getBytes(charset(cs));
    }

    public static byte[] encode(XmlNode root) {
        return encode(root, "GB2312");
    }

    static String toXml(XmlNode root) {
        StringBuilder sb = new StringBuilder();
        write(sb, root, 0);
        return sb.toString();
    }

    private static void write(StringBuilder sb, XmlNode n, int depth) {
        for (int i = 0; i < depth; i++) {
            sb.append("  ");
        }
        sb.append('<').append(n.name());
        for (Map.Entry<String, String> a : n.attributes().entrySet()) {
            sb.append(' ').append(a.getKey()).append("=\"").append(escape(a.getValue())).append('"');
        }
        sb.append('>');
        if (n.children().isEmpty()) {
            sb.append(escape(n.text()));
        } else {
            sb.append("\r\n");
            for (XmlNode c : n.children()) {
                write(sb, c, depth + 1);
            }
            for (int i = 0; i < depth; i++) {
                sb.append("  ");
            }
        }
        sb.append("</").append(n.name()).append(">\r\n");
    }

    static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&':
                    sb.append("&amp;");
                    break;
                case '<':
                    sb.append("&lt;");
                    break;
                case '>':
                    sb.append("&gt;");
                    break;
                case '"':
                    sb.append("&quot;");
                    break;
                default:
                    sb.append(c);
            }
        }
        return sb.toString();
    }

    static Charset charset(String name) {
        String n = name.trim().toUpperCase(Locale.ROOT);
        if (n.equals("GB2312") || n.equals("GBK") || n.equals("GB18030") || n.equals("GB-2312")) {
            return GB18030;
        }
        try {
            return Charset.forName(n);
        } catch (RuntimeException e) {
            return StandardCharsets.UTF_8;
        }
    }

    private static String strictDecode(byte[] data, Charset cs) {
        try {
            return cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }
}
