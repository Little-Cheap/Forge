package com.forge.channel.wecom;

import com.forge.channel.message.ChannelRuntimeClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 企业微信消息构建。企业微信应用消息对正文长度限制较严（markdown 约 4096 字节），
 * 因此答案按段落切分为多条消息，最后一条附引用与「转人工」说明；
 * 工单回执使用模板卡片，其余通知退化为 markdown。
 */
@Component
public class WeComMessageBuilder {

    private static final int MARKDOWN_MAX_CHARS = 1800;

    public List<String> answerSegments(String answer, List<ChannelRuntimeClient.Citation> citations,
                                       boolean group, String consoleBaseUrl) {
        String text = answer == null ? "" : answer.strip();
        StringBuilder builder = new StringBuilder(text);
        if (citations != null && !citations.isEmpty()) {
            builder.append("\n\n> 参考依据\n");
            int max = group ? 2 : 3;
            for (int index = 0; index < Math.min(max, citations.size()); index += 1) {
                ChannelRuntimeClient.Citation citation = citations.get(index);
                builder.append("> ").append(index + 1).append(". ")
                        .append(citation.documentTitle() == null ? "知识文档" : citation.documentTitle())
                        .append('\n');
            }
        }
        builder.append("\n回复「转人工」可创建工单。");
        List<String> segments = chunk(builder.toString(), MARKDOWN_MAX_CHARS);
        if (segments.isEmpty()) {
            segments.add("抱歉，这次没有生成有效答案，请换个问法或回复「转人工」。");
        }
        return segments;
    }

    public String bindingGuide(String reason, String consoleBaseUrl) {
        String detail = switch (reason == null ? "" : reason) {
            case "member_left" -> "你在企业微信通讯录中的状态为「已离职」，已无法继续使用知识问答。如有疑问请联系管理员。";
            case "member_disabled" -> "你在企业微信通讯录中的账号已被禁用或未激活，暂时无法使用知识问答。";
            case "contact_unavailable" -> "企业微信通讯录暂时不可用，无法校验身份，请稍后再试。";
            case "profile_incomplete" -> "企业微信账号缺少工号（别名）、邮箱与手机号，无法自动匹配平台账号。";
            case "auto_bind_disabled" -> "本租户关闭了自动绑定，请联系管理员在 Forge 控制台完成身份绑定。";
            case "member_inactive" -> "你在 Forge 平台上的账号已停用，请联系管理员恢复后再使用。";
            default -> "没有找到对应的 Forge 平台账号，请联系管理员核对工号、企业邮箱或手机号。";
        };
        return "**需要先绑定身份**\n\n" + detail + "\n\n绑定后即可提问、转工单；未绑定前不会返回任何知识内容。"
                + (consoleBaseUrl == null ? "" : "\n\n[打开 Forge 控制台](" + consoleBaseUrl + "/settings/channels)");
    }

    public String unsupportedHint(String msgType) {
        String label = switch (msgType == null ? "" : msgType) {
            case "image" -> "图片";
            case "voice" -> "语音";
            case "video" -> "视频";
            case "file" -> "文件";
            case "location" -> "位置";
            case "link" -> "链接";
            default -> "该类型";
        };
        return "目前只支持文本提问，暂时无法解析" + label + "内容。\n\n"
                + "可以把关键信息用文字发给我；如需人工处理，请回复「转人工」创建工单。";
    }

    public String groupUnauthorized() {
        return "本群尚未开通 Forge 助手，请群管理员在 Forge 控制台「渠道配置 · 企业微信」中授权本群后再试。";
    }

    public String welcome(String botName) {
        return "你好，我是 " + botName + "，可以回答企业知识问题并支持转人工。"
                + "单聊直接提问即可；群聊请 @我 再提问。";
    }

    public String ticketReceipt(String ticketNo, String title, String status, String consoleBaseUrl,
                                String ticketId) {
        return "**工单已创建**\n\n工单号：" + ticketNo + "\n标题：" + title + "\n状态：" + status
                + (consoleBaseUrl == null ? "" : "\n\n[在控制台查看](" + consoleBaseUrl
                + "/service/tickets/" + ticketId + ")");
    }

    /** 模板卡片：工单回执/进展。企业微信卡片只支持跳转链接，不承载审批动作。 */
    public Map<String, Object> ticketCard(String title, String desc, String ticketNo,
                                          String status, String consoleBaseUrl, String ticketId) {
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("card_type", "text_notice");
        card.put("source", Map.of("desc", "Forge 工单", "desc_color", 0));
        card.put("main_title", Map.of("title", title, "desc", desc == null ? "" : desc));
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(Map.of("keyname", "工单号", "value", ticketNo == null ? "" : ticketNo));
        rows.add(Map.of("keyname", "状态", "value", status == null ? "" : status));
        card.put("horizontal_content_list", rows);
        String url = consoleBaseUrl == null ? null
                : consoleBaseUrl + "/service/tickets/" + (ticketId == null ? "" : ticketId);
        if (url != null) {
            card.put("jump_list", List.of(Map.of("type", 1, "url", url, "title", "查看详情")));
            card.put("card_action", Map.of("type", 1, "url", url));
        }
        return card;
    }

    /** 自检测试用的通用通知卡片。 */
    public Map<String, Object> noticeCard(String title, String desc, String consoleBaseUrl) {
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("card_type", "text_notice");
        card.put("source", Map.of("desc", "Forge 渠道自检", "desc_color", 1));
        card.put("main_title", Map.of("title", title, "desc", desc == null ? "" : desc));
        if (consoleBaseUrl != null) {
            card.put("jump_list", List.of(Map.of("type", 1, "url", consoleBaseUrl,
                    "title", "打开 Forge 控制台")));
            card.put("card_action", Map.of("type", 1, "url", consoleBaseUrl));
        }
        return card;
    }

    /** 按段落切分，避免把一条消息切在句子中间；超长段落再按长度硬切。 */
    public List<String> chunk(String text, int maxChars) {
        List<String> result = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return result;
        }
        StringBuilder current = new StringBuilder();
        for (String paragraph : text.split("\n\n")) {
            String block = paragraph.strip();
            if (block.isEmpty()) {
                continue;
            }
            if (block.length() > maxChars) {
                if (current.length() > 0) {
                    result.add(current.toString().strip());
                    current.setLength(0);
                }
                for (int index = 0; index < block.length(); index += maxChars) {
                    result.add(block.substring(index, Math.min(index + maxChars, block.length())));
                }
                continue;
            }
            if (current.length() + block.length() + 2 > maxChars && current.length() > 0) {
                result.add(current.toString().strip());
                current.setLength(0);
            }
            if (current.length() > 0) {
                current.append("\n\n");
            }
            current.append(block);
        }
        if (current.length() > 0) {
            result.add(current.toString().strip());
        }
        return result;
    }
}
