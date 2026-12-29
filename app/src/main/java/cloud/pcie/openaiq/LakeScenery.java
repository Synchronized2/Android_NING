package cloud.pcie.openaiq;

import android.content.Context;
import android.graphics.*;
import android.util.AttributeSet;
import android.view.View;

/** Keep the sun circular across aspect ratios. The stage is behind the transparent WebView. */
public final class LakeScenery extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    public LakeScenery(Context c, AttributeSet attrs) {
        super(c, attrs);
    }

    private void shape(Canvas c, int color, String data) {
        paint.setColor(color);
        path.set(androidx.core.graphics.PathParser.createPathFromPathData(data));
        c.drawPath(path,paint);
    }

    @Override protected void onDraw(Canvas c) {
        float w=getWidth(), h=getHeight();
        if (h==0 || w==0) return;
        paint.setShader(new LinearGradient(0,0,0,h,0xffe1efe9,0xfffff3dc,Shader.TileMode.CLAMP));
        c.drawPaint(paint);
        paint.setShader(null);
        paint.setColor(0xbaf6ba91);
        c.drawCircle(w*.69f,h*.345f,Math.min(w*.234f,h*.23f),paint);
        c.save();
        c.scale(w/376f,h/420f);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.4f);
        shape(c,0xfffffaf0,"M260 123h110m-60 9h50M38 177h80m-38 7h80");
        shape(c,0xff42645a,"M275 74q6-2 11 3 3-8 11-9M303 94q5-2 8 2 2-6 7-6M86 150q6-3 10 1 4-6 9-6");
        paint.setStyle(Paint.Style.FILL);
        shape(c,0xffc3d5c8,"M0 213L48 187 119 230 210 202 283 225 376 163V420H0Z");
        shape(c,0xff92b7ac,"M0 223L34 211 86 242 112 235 215 273 322 201 376 226V420H0Z");
        shape(c,0xff639489,"M0 261L37 242 125 284 208 286 284 268 376 223V420H0Z");
        shape(c,0xffcde0d6,"M0 286Q167 271 376 286V420H0Z");
        shape(c,0xff41796b,"M0 257q34 7 68 42l53 11H0ZM376 240q-35 29-74 55l-49 7h123Z");
        paint.setStyle(Paint.Style.STROKE);
        shape(c,0xaaffffff,"M5 303h155m111-10h89m-296 29h170m29 13h100m-322 22h100");
        paint.setStyle(Paint.Style.FILL);
        c.restore();
        paint.setColor(Color.WHITE);
        paint.setShader(new LinearGradient(0,h*.53f,0,h,0x00faf9f5,Lake.PAPER,Shader.TileMode.CLAMP));
        c.drawPaint(paint);
    }
}
