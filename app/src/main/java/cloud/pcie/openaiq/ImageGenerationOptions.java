package cloud.pcie.openaiq;

/** Immutable request choices: retained on the response so retry repeats the same job. */
final class ImageGenerationOptions {
    static final String ORIGINAL = "auto";
    static final String[] RATIOS = {"原比例", "1:1", "3:4", "9:16", "16:9"};
    static final String[] SIZES = {ORIGINAL, "1024x1024", "960x1280", "864x1536", "1536x864"};
    static final String[] STYLES = {"默认", "二次元", "写实", "科幻"};
    static final String[] QUALITIES = {"low", "medium", "high"};
    final String size;
    final String quality;

    ImageGenerationOptions(String size, String quality) {
        this.size = size;
        this.quality = quality;
    }

    static String prompt(String description, int ratio, int style) {
        String result = description.trim();
        if (ratio != 0) result += "\n画面宽高比：" + RATIOS[ratio] + "。";
        if (style > 0) result += "\n视觉风格：" + STYLES[style] + "。";
        return result;
    }

    // Match the reference on the model's 16-pixel grid, near the existing 1 MP presets.
    // Keep auto for unreadable images and panoramas outside the supported 3:1 range.
    static String referenceSize(int width, int height) {
        if (width <= 0 || height <= 0) return ORIGINAL;
        double aspect = (double) Math.max(width, height) / Math.min(width, height);
        if (aspect > 3) return ORIGINAL;
        int bestShort = 0, bestLong = 0;
        double bestError = Double.MAX_VALUE;
        for (int shortSide = 32; shortSide <= 72; shortSide++) {
            int longSide = (int) Math.round(shortSide * aspect);
            int area = shortSide * longSide;
            // 3,200–5,625 blocks of 16 x 16 pixels, or 0.82–1.44 MP.
            if (area < 3200 || area > 5625) continue;
            double error = Math.abs((double) longSide / shortSide - aspect);
            if (error < bestError || (error == bestError
                    && Math.abs(area - 4096) < Math.abs(bestShort * bestLong - 4096))) {
                bestError = error;
                bestShort = shortSide;
                bestLong = longSide;
            }
        }
        return width >= height ? (bestLong * 16) + "x" + (bestShort * 16)
                : (bestShort * 16) + "x" + (bestLong * 16);
    }
}
