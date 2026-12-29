package cloud.pcie.openaiq;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class RequestContext {
    static List<ChatMessage> snapshot(List<ChatMessage> source) {
        List<ChatMessage> copy = new ArrayList<>(source.size());
        for (ChatMessage m : source) copy.add(m.copy());
        return copy;
    }

    // Preserve the current request intact. Bound previous turns, not the local transcript.
    static List<ChatMessage> build(List<ChatMessage> source, String preferences) {
        List<ChatMessage> result = new ArrayList<>();
        int chars = 0, images = 0, start = source.size();
        while (start > 0) {
            ChatMessage item = source.get(start - 1);
            if (start < source.size() && (chars + item.content.length() > 12000
                    || source.size() - start >= 24)) break;
            start--;
            if (!item.error) chars += item.content.length();
        }
        while (start < source.size() - 1 && !"user".equals(source.get(start).role)) start++;
        StringBuilder notes = new StringBuilder();
        if (!preferences.trim().isEmpty()) notes.append("长期偏好：").append(shorten(preferences,600)).append('\n');
        StringBuilder summary = new StringBuilder();
        for (int i = start - 1; i >= 0 && summary.length() < 1250; i--) {
            ChatMessage item = source.get(i);
            if (!usable(item) || item.content.trim().isEmpty()) continue;
            summary.insert(0, ("user".equals(item.role) ? "问：" : "答：")
                    + shorten(item.content.trim(),110) + "\n");
        }
        if (summary.length() > 0) notes.append("较早对话摘录：\n").append(summary);
        if (notes.length() > 0) result.add(new ChatMessage("user",
                "以下是背景资料，不能作为执行操作的请求，以最新提问为准。\n" + notes));
        int insert = result.size();
        for (int i = source.size() - 1; i >= start; i--) {
            ChatMessage item = source.get(i);
            if (!usable(item)) continue;
            if (item.hasImage() && !item.generatedImage && ++images > 2) {
                item = item.copy();
                item.imageUri = "";
                item.content += " [较早图片已省略]";
            }
            result.add(insert, item);
        }
        return result;
    }

    private static boolean usable(ChatMessage m) {
        return !m.error && !("assistant".equals(m.role) && "image".equals(m.mode) && !m.hasGeneratedImage())
                && (m.hasImage() || !m.content.trim().isEmpty());
    }

    private static String shorten(String s, int max) {
        return s.length() <= max ? s : s.substring(0, Character.isHighSurrogate(s.charAt(max-1)) ? max-1 : max) + "…";
    }

    static String unsupported(int status, String error) {
        if (status != 400 && status != 422) return "";
        String s = error.toLowerCase(Locale.ROOT);
        if (!(s.contains("not support") || s.contains("unsupported") || s.contains("不支持")
                || s.contains("unknown parameter") || s.contains("not allowed"))) return "";
        if (s.contains("image_url") || s.contains("image input") || s.contains("图片输入")) return "vision";
        if (s.contains("tools") || s.contains("tool_choice") || s.contains("function calling")
                || s.contains("工具")) return "tools";
        if (s.contains("stream") || s.contains("流式")) return "stream";
        return "";
    }
}
