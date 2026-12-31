package cloud.pcie.openaiq;

import android.app.Activity;
import java.util.List;

final class DeviceActionUseCase {
    private final DeviceActionExecutor actionExecutor;

    DeviceActionUseCase(Activity owner) { actionExecutor = new DeviceActionExecutor(owner); }

    DeviceActionExecutor.Result local(String text) {
        DeviceAction action = LocalIntentParser.parse(text);
        return action == null ? null : actionExecutor.execute(action);
    }

    void close() { actionExecutor.close(); }

    void appendToolResults(List<OpenAiClient.ToolCall> calls, ChatMessage message, String userText) {
        StringBuilder results = new StringBuilder();
        boolean anySuccess = false;
        for (OpenAiClient.ToolCall call : calls) {
            if ("generate_image".equals(call.name) || "get_weather".equals(call.name)) {
                continue;
            }
            DeviceAction action = actionExecutor.fromToolCall(call);
            DeviceActionExecutor.Result result = DeviceActionPolicy.isExplicitlyAuthorized(action, userText)
                    ? actionExecutor.execute(action)
                    : new DeviceActionExecutor.Result(
                            false,
                            "未执行：没有检测到明确的本机操作请求。");
            if (results.length() > 0) {
                results.append('\n');
            }
            results.append(result.message);
            anySuccess |= result.success;
        }
        if (!message.content.trim().isEmpty()) {
            message.content += "\n\n";
        }
        message.content += results;
        message.error = !anySuccess;
    }
}
