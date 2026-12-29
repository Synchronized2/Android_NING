package cloud.pcie.openaiq;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.*;
import android.widget.*;

final class Lake {
    static final int INK=0xff193d38, GREEN=0xff176352, MUTED=0xff597269,
            SOFT=0xffe9efe9, PAPER=0xfffaf9f5, SKY=0xffe1efe9, EDGE=0xffdce6de;

    static int dp(Context c,float d) { return Math.round(d*c.getResources().getDisplayMetrics().density); }
    static GradientDrawable shape(Context c, int color, int radius, int stroke) {
        GradientDrawable g=new GradientDrawable();
        g.setCornerRadius(dp(c,radius));
        g.setColor(color);
        if(stroke!=0) g.setStroke(dp(c,1),stroke);
        return g;
    }

    static void tab(Button b,int icon,boolean chosen) {
        if (b.getTag()!=null && b.isSelected()==chosen) return;
        b.setTag(icon);
        b.setSelected(chosen);
        Context c=b.getContext();
        int tone=chosen?GREEN:MUTED;
        b.setTextColor(tone);
        b.setTypeface(null,chosen?Typeface.BOLD:Typeface.NORMAL);
        Drawable symbol=c.getDrawable(icon).mutate();
        symbol.setTint(tone);
        InsetDrawable badge=new InsetDrawable(symbol,dp(c,17),dp(c,3),dp(c,17),dp(c,3));
        LayerDrawable top=new LayerDrawable(new Drawable[]{
                shape(c,chosen?0xffd7ebe1:0,18,0),badge});
        top.setBounds(0,0,dp(c,56),dp(c,28));
        b.setCompoundDrawables(null,top,null,null);
    }

    static void mic(ImageButton b,boolean listening,boolean processing) {
        Context c=b.getContext();
        int fill=listening?0xffcb603f:processing?0xff527d73:GREEN;
        b.setBackground(shape(c,fill,48,0));
        b.setImageResource(listening?R.drawable.ic_stop:processing?R.drawable.lake_voice:R.drawable.lake_mic);
        ((android.view.View)b.getParent()).setBackground(shape(c,listening?0xffffe3d4:0xffdeece3,50,
                listening?0xffedaf9f:0xffc5dfd3));
    }

    static GradientDrawable bubble(Context c,boolean user) {
        GradientDrawable g=shape(c,user?0xff226653:Color.WHITE,19,0);
        float a=dp(c,5), r=dp(c,19);
        g.setCornerRadii(user?new float[]{r,r,a,a,r,r,r,r}:new float[]{a,a,r,r,r,r,r,r});
        return g;
    }
}
