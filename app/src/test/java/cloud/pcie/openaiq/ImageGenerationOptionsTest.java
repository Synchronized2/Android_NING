package cloud.pcie.openaiq;

import org.junit.Test;
import org.json.JSONObject;
import static org.junit.Assert.*;

public class ImageGenerationOptionsTest {
    @Test public void defaultLeavesTextCompositionOpen() throws Exception {
        assertEquals("原比例", ImageGenerationOptions.RATIOS[0]);
        String prompt = ImageGenerationOptions.prompt("  山间日出  ", 0, 2);
        assertEquals("山间日出\n视觉风格：写实。", prompt);
        assertEquals("auto", OpenAiClient.imagePayload("gpt-image-2", prompt,
                new ImageGenerationOptions(ImageGenerationOptions.SIZES[0], "medium")).getString("size"));
    }

    @Test public void presetAndQualitySurviveRetry() throws Exception {
        String[] aspects = {"原比例", "1:1", "3:4", "9:16", "16:9"};
        assertArrayEquals(aspects, ImageGenerationOptions.RATIOS);
        for (int i = 0; i < aspects.length; i++) {
            ChatMessage job = new ChatMessage("assistant", "");
            job.imageSize = ImageGenerationOptions.SIZES[i];
            job.imageQuality = "high";
            job.imagePrompt = ImageGenerationOptions.prompt("天空", i, 0);
            ChatMessage restored = ChatMessage.fromJson(job.toJson());
            JSONObject payload = OpenAiClient.imagePayload("gpt-image-2", restored.imagePrompt,
                    new ImageGenerationOptions(restored.imageSize, restored.imageQuality));
            assertEquals("high", payload.getString("quality"));
            assertEquals(job.imageSize, payload.getString("size"));
            if (i != 0) {
                assertTrue(payload.getString("prompt").contains(aspects[i]));
                String[] ratio = aspects[i].split(":");
                checkRatio(job.imageSize, Integer.parseInt(ratio[0]), Integer.parseInt(ratio[1]), 0);
            }
        }
    }

    @Test public void referenceKeepsOrientationAndAspectWithinPixelGrid() {
        int[][] references = {{1024,1024}, {1080,2400}, {4032,3024}, {3024,4032}, {1920,1080},
                {1080,1920}, {720,480}, {2700,900}, {900,2700}};
        for (int[] ref : references) {
            checkRatio(ImageGenerationOptions.referenceSize(ref[0], ref[1]), ref[0], ref[1], 0);
        }
        checkRatio(ImageGenerationOptions.referenceSize(1264,2780),1264,2780,0.005);
        assertEquals("auto", ImageGenerationOptions.referenceSize(-1, 20));
        assertEquals("auto", ImageGenerationOptions.referenceSize(4000, 500));
    }

    private static void checkRatio(String size, int width, int height, double tolerance) {
        String[] parts = size.split("x");
        int w = Integer.parseInt(parts[0]), h = Integer.parseInt(parts[1]);
        assertEquals(0, w % 16);
        assertEquals(0, h % 16);
        assertTrue(w * h >= 819200 && w * h <= 1440000);
        assertEquals((double) width / height, (double) w / h, tolerance);
    }
}
