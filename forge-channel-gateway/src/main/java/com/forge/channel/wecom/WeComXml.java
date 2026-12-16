package com.forge.channel.wecom;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * 企业微信回调 XML 的最小读写工具。
 *
 * <p>解析时禁用 DTD 与外部实体（XXE），只保留一层子节点文本；构建时统一转义，
 * 避免把用户输入直接拼进回复 XML。
 */
public final class WeComXml {

    private WeComXml() {
    }

    public static Map<String, String> parse(String xml) {
        if (xml == null || xml.isBlank()) {
            return Map.of();
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setExpandEntityReferences(false);
            factory.setNamespaceAware(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document document = builder.parse(new ByteArrayInputStream(
                    xml.getBytes(StandardCharsets.UTF_8)));
            Element root = document.getDocumentElement();
            Map<String, String> values = new LinkedHashMap<>();
            NodeList children = root.getChildNodes();
            for (int index = 0; index < children.getLength(); index += 1) {
                Node node = children.item(index);
                if (node.getNodeType() != Node.ELEMENT_NODE) {
                    continue;
                }
                values.put(node.getNodeName(), node.getTextContent());
            }
            return values;
        } catch (Exception ex) {
            throw new WeComCrypto.WeComProtocolException("企业微信回调报文不是合法 XML", ex);
        }
    }

    public static String build(Map<String, String> values) {
        StringBuilder builder = new StringBuilder("<xml>");
        values.forEach((key, value) -> {
            if (key == null || value == null) {
                return;
            }
            builder.append('<').append(key).append("><![CDATA[")
                    .append(value.replace("]]>", "]]&gt;"))
                    .append("]]></").append(key).append('>');
        });
        return builder.append("</xml>").toString();
    }

    public static String buildReply(String toUser, String fromUser, long createTime, String content) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("ToUserName", toUser);
        values.put("FromUserName", fromUser);
        values.put("CreateTime", String.valueOf(createTime));
        values.put("MsgType", "text");
        values.put("Content", content == null ? "" : content);
        return build(values);
    }
}
