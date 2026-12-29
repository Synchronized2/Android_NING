package cloud.pcie.openaiq;

import org.junit.Test;

import static org.junit.Assert.*;

public class QwenChatTest {
    @Test public void sharedNodeSurvivesPresetAndSwitchBack() {
        AppSettings settings = new AppSettings("https://custom.invalid", "shared", "custom", "image", "");
        assertFalse(settings.usesQwenChat());
        settings.withQwenChat(true, "preset");
        assertEquals("qwen3.8-flash", settings.activeChatModel());
        assertEquals("https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions",
                OpenAiClient.buildEndpoint(settings.activeChatUrl()));
        assertEquals("preset", settings.activeChatKey());
        assertEquals("shared", settings.chatApiKey);
        assertEquals("shared", settings.imageApiKey);
        assertEquals("https://custom.invalid", settings.imageBaseUrl);
        settings.withQwenChat(false, "preset");
        assertEquals("shared", settings.activeChatKey());
        assertEquals("custom", settings.activeChatModel());
        assertEquals("https://custom.invalid", settings.activeChatUrl());
    }

    @Test public void presetWorksWithoutCustomCredentialsAndDoesNotEnableImages() {
        AppSettings settings = new AppSettings("", "", "", "image", "");
        assertFalse(settings.isChatConfigured());
        settings.withQwenChat(true, "preset");
        assertTrue(settings.isChatConfigured());
        assertFalse(settings.isImageConfigured());
    }

    @Test public void missingPresetNeverFallsBackToAnotherKey() {
        AppSettings settings = new AppSettings(false, "https://custom.invalid", "chat",
                "https://images.invalid", "images", "custom", "image", "", false, "",
                "general", 0, 0, 0, true, "hiyori").withQwenChat(true, "");
        assertFalse(settings.isChatConfigured());
        assertEquals("", settings.activeChatKey());
        assertTrue(settings.isImageConfigured());
        assertEquals("images", settings.imageApiKey);
        assertEquals("https://images.invalid", settings.imageBaseUrl);
    }
}
