package cloud.pcie.openaiq;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Image workspace; callbacks reuse the same persisted generation pipeline as chat. */
final class ImageWorkbenchView extends LinearLayout {
    interface Actions {
        void generate();
        void pickReference();
        void clearReference();
        void retry();
        void openImage(ChatMessage image, List<ChatMessage> gallery);
    }

    private final Paint whitePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint greenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Actions actions;
    private final ExecutorService thumbnails = Executors.newSingleThreadExecutor();
    private final ArrayList<ChatMessage> gallery = new ArrayList<>();
    private final ArrayList<View> choices = new ArrayList<>();
    private final EditText prompt;
    private final Button generate;
    private final Button reference;
    private final Button removeReference;
    private final Button retry;
    private final TextView model;
    private final TextView jobStatus;
    private final TextView referenceName;
    private final ImageView referencePreview;
    private final LinearLayout referenceRow;
    private final LinearLayout recent;
    private int ratioIndex;
    private int styleIndex;
    private int qualityIndex = 1;
    private String gallerySignature = "";

    ImageWorkbenchView(Context context, Actions actions) {
        super(context);
        this.actions = actions;
        whitePaint.setColor(Color.WHITE);
        whitePaint.setStrokeWidth(d(2));
        greenPaint.setColor(Lake.GREEN);
        setId(R.id.imageWorkbench);
        setOrientation(VERTICAL);
        setPadding(d(19), 0, d(19), 0);
        ScrollView scroll = new ScrollView(context);
        addView(scroll, new LayoutParams(-1, 0, 1));
        LinearLayout content = column();
        content.setPadding(0,d(4),0,d(12));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        LinearLayout top = row();
        TextView title = heading("创作");
        title.setTextSize(25);
        top.addView(title, new LayoutParams(0,d(52),1));
        Button library = button("作品库");
        library.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.lake_image,0,0,0);
        library.setCompoundDrawablePadding(d(5));
        library.setOnClickListener(v -> new ArtworkGallery((android.app.Activity) context,
                new ConversationStore(context)).show());
        top.addView(library,new LayoutParams(-2,d(44)));
        content.addView(top);
        LinearLayout description = column();
        description.setPadding(d(12),d(9),d(12),d(2));
        description.setBackground(Lake.shape(context,Color.WHITE,19,Lake.EDGE));
        content.addView(description);
        prompt = new EditText(context);
        prompt.setId(R.id.imagePromptInput);
        prompt.setHint("描述你想生成的图片…");
        prompt.setTextColor(Lake.INK);
        prompt.setHintTextColor(Lake.MUTED);
        prompt.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(16));
        prompt.setGravity(Gravity.TOP | Gravity.START);
        prompt.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        prompt.setFilters(new InputFilter[]{new InputFilter.LengthFilter(500)});
        prompt.setPadding(d(3), d(4), d(3), 0);
        prompt.setBackgroundColor(Color.TRANSPARENT);
        description.addView(prompt, new LayoutParams(-1, d(86)));
        LinearLayout toolbar = row();
        reference = button("参考图");
        reference.setId(R.id.imageReferenceButton);
        reference.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.lake_plus,0,0,0);
        reference.setOnClickListener(v -> actions.pickReference());
        toolbar.addView(reference,new LayoutParams(-2,d(44)));
        model = label("",12);
        model.setTextColor(Lake.MUTED);
        model.setSingleLine(true);
        model.setEllipsize(android.text.TextUtils.TruncateAt.END);
        model.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        toolbar.addView(model,new LayoutParams(0,d(44),1));
        TextView counter = label("0/500",11);
        counter.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        counter.setTextColor(Lake.MUTED);
        toolbar.addView(counter,new LayoutParams(d(60),d(44)));
        description.addView(toolbar);
        prompt.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { counter.setText(s.length() + "/500"); }
            public void afterTextChanged(Editable s) { }
        });

        referenceRow = row();
        referenceRow.setPadding(d(6), d(5), d(6), d(5));
        referencePreview = new ImageView(context);
        referencePreview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        referenceRow.addView(referencePreview, new LayoutParams(d(36), d(36)));
        referenceName = label("", 12);
        referenceName.setSingleLine(true);
        referenceName.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        referenceName.setPadding(d(8), 0, d(8), 0);
        referenceRow.addView(referenceName, new LayoutParams(0, -2, 1));
        removeReference = button("移除");
        removeReference.setOnClickListener(v -> actions.clearReference());
        referenceRow.addView(removeReference, new LayoutParams(d(52), d(36)));
        referenceRow.setVisibility(GONE);
        content.addView(referenceRow);

        LinearLayout styles = panel(content, "画面风格");
        addChoices(styles, new String[]{"默认","动漫","写实","科幻"}, 1);
        addChoices(panel(content, "图片比例"), ImageGenerationOptions.RATIOS, 0);
        addChoices(panel(content, "生成质量"), new String[]{"快速", "标准", "高清"}, 2);

        generate = button("生成图片");
        generate.setId(R.id.generateImageButton);
        generate.setTextSize(16);
        generate.setTextColor(Color.WHITE);
        generate.setTypeface(null, android.graphics.Typeface.BOLD);
        generate.setBackground(Lake.shape(context,Lake.GREEN,26,0));
        generate.setOnClickListener(v -> actions.generate());
        LayoutParams generateParams = new LayoutParams(-1,d(50));
        generateParams.topMargin = d(17);
        content.addView(generate,generateParams);

        LinearLayout job = column();
        content.addView(job, new LayoutParams(-1, -2));
        jobStatus = label("", 12);
        jobStatus.setId(R.id.imageJobStatus);
        jobStatus.setPadding(d(8), d(8), d(8), d(6));
        job.addView(jobStatus);
        retry = button("重试这次生图");
        retry.setId(R.id.imageRetryButton);
        retry.setOnClickListener(v -> actions.retry());
        job.addView(retry, new LayoutParams(-1, d(36)));
        retry.setVisibility(GONE);


        LinearLayout recentPanel = panel(content, null);
        LinearLayout recentHeader = row();
        recentHeader.addView(heading("最近作品"), new LayoutParams(0, d(40), 1));
        Button all = button("全部  ›");
        all.setOnClickListener(v -> showGallery());
        recentHeader.addView(all, new LayoutParams(d(68),d(44)));
        recentPanel.addView(recentHeader);
        HorizontalScrollView strip = new HorizontalScrollView(context);
        strip.setHorizontalScrollBarEnabled(false);
        strip.setFillViewport(true);
        recent = row();
        strip.addView(recent);
        recentPanel.addView(strip, new LayoutParams(-1,d(118)));
        updateGallery(new ArrayList<>());
    }

    void setDraft(String text) {
        prompt.setText(text);
        prompt.setSelection(prompt.length());
        if (text.length() > prompt.length()) android.widget.Toast.makeText(getContext(),
                "已截取前 500 字，可编辑后再生成",android.widget.Toast.LENGTH_SHORT).show();
    }

    void setModelLabel(String value) { model.setText(value); }

    String description() { return prompt.getText().toString().trim(); }
    void clearDraft() { prompt.setText(""); }
    String generationPrompt() { return ImageGenerationOptions.prompt(description(), ratioIndex, styleIndex); }
    ImageGenerationOptions options() {
        return new ImageGenerationOptions(ImageGenerationOptions.SIZES[ratioIndex], ImageGenerationOptions.QUALITIES[qualityIndex]);
    }

    void saveState(Bundle state) {
        state.putString("studio_prompt", prompt.getText().toString());
        state.putString("studio_size", ImageGenerationOptions.SIZES[ratioIndex]);
        state.putInt("studio_style", styleIndex);
        state.putInt("studio_quality", qualityIndex);
    }

    void restoreState(Bundle state) {
        if (state == null) return;
        prompt.setText(state.getString("studio_prompt", ""));
        // Old bundles stored a zero-based index starting at 1:1.
        int legacy = state.getInt("studio_ratio", -1) + 1;
        ratioIndex = state.containsKey("studio_size")
                ? java.util.Arrays.asList(ImageGenerationOptions.SIZES).indexOf(state.getString("studio_size"))
                : legacy;
        if (ratioIndex < 0 || ratioIndex >= ImageGenerationOptions.SIZES.length) ratioIndex = 0;
        styleIndex = Math.max(0, Math.min(3, state.getInt("studio_style")));
        qualityIndex = Math.max(0, Math.min(2, state.getInt("studio_quality", 1)));
        updateSelection();
    }

    void setReference(String uri, String name) {
        referenceRow.setVisibility(uri.isEmpty() ? GONE : VISIBLE);
        referenceName.setText(name);
        if (uri.isEmpty()) { referencePreview.setTag(null); referencePreview.setImageDrawable(null); }
        else if (!uri.equals(referencePreview.getTag())) loadThumbnail(referencePreview, uri);
    }

    void updateJob(boolean busy, boolean imageJob, ChatMessage latest) {
        prompt.setEnabled(!busy);
        reference.setEnabled(!busy);
        removeReference.setEnabled(!busy);
        for (View choice : choices) choice.setEnabled(!busy);
        generate.setText(busy ? (imageJob ? "停止生成" : "准备中…") : "生成图片");
        generate.setEnabled(!busy || imageJob);
        jobStatus.setText(busy ? (imageJob ? "正在生成图片，可切换到对话页查看进度…" : "正在准备图片任务…")
                : latest == null ? "" : latest.content + (latest.meta.isEmpty() ? "" : " · " + latest.meta));
        jobStatus.setTextColor(latest != null && latest.error && !busy ? 0xffac392b : Lake.GREEN);
        jobStatus.setVisibility(jobStatus.length() == 0 ? GONE : VISIBLE);
        retry.setVisibility(!busy && latest != null && latest.error && latest.retryable ? VISIBLE : GONE);
    }

    void updateGallery(List<ChatMessage> images) {
        StringBuilder signature = new StringBuilder();
        for (ChatMessage image : images) signature.append(image.imageUri).append('\n');
        if (signature.toString().equals(gallerySignature) && recent.getChildCount() > 0) return;
        gallerySignature = signature.toString();
        gallery.clear();
        gallery.addAll(images);
        recent.removeAllViews();
        if (gallery.isEmpty()) {
            TextView empty = label("还没有作品\n生成的图片会保存在这里", 13);
            empty.setTextColor(Lake.MUTED);
            empty.setGravity(Gravity.CENTER);
            recent.addView(empty, new LayoutParams(-1,d(104)));
        }
        for (int i = 0; i < Math.min(8, gallery.size()); i++) {
            ChatMessage image = gallery.get(i);
            ImageView thumbnail = thumbnail(image);
            LayoutParams params = new LayoutParams(d(151), d(112));
            params.setMarginEnd(d(6));
            recent.addView(thumbnail, params);
        }
    }

    private ImageView thumbnail(ChatMessage message) {
        ImageView image = new ImageView(getContext());
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackground(Lake.shape(getContext(),Lake.SOFT,14,0));
        image.setClipToOutline(true);
        image.setPadding(d(3), d(3), d(3), d(3));
        image.setContentDescription("查看生成图片：" + message.imageName);
        loadThumbnail(image, message.imageUri);
        image.setOnClickListener(v -> actions.openImage(message, new ArrayList<>(gallery)));
        return image;
    }

    private void showGallery() {
        if (gallery.isEmpty()) {
            new AlertDialog.Builder(getContext()).setTitle("全部作品").setMessage("还没有生成的图片。")
                    .setPositiveButton("知道了", null).show();
            return;
        }
        ScrollView scroll = new ScrollView(getContext());
        LinearLayout grid = column();
        grid.setPadding(d(12), d(8), d(12), d(8));
        scroll.addView(grid);
        Button more = button("加载更多");
        int[] shown = {0};
        Runnable append = () -> {
            grid.removeView(more);
            int end = Math.min(gallery.size(), shown[0] + 12);
            while (shown[0] < end) {
                LinearLayout row = row();
                for (int col = 0; col < 3; col++) {
                    LayoutParams cell = new LayoutParams(0, d(100), 1);
                    cell.setMargins(d(3), d(3), d(3), d(3));
                    row.addView(shown[0] < end ? thumbnail(gallery.get(shown[0]++)) : new View(getContext()), cell);
                }
                grid.addView(row);
            }
            if (shown[0] < gallery.size()) grid.addView(more);
        };
        more.setOnClickListener(v -> append.run());
        append.run();
        new AlertDialog.Builder(getContext()).setTitle("全部作品 · " + gallery.size())
                .setView(scroll).setNegativeButton("关闭", null).show();
    }

    private void loadThumbnail(ImageView target, String uri) {
        target.setTag(uri);
        target.setImageDrawable(null);
        thumbnails.execute(() -> {
            Bitmap bitmap = null;
            try {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                try (InputStream input = getContext().getContentResolver().openInputStream(Uri.parse(uri))) {
                    BitmapFactory.decodeStream(input, null, options);
                }
                options.inSampleSize = 1;
                while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 400) options.inSampleSize *= 2;
                options.inJustDecodeBounds = false;
                try (InputStream input = getContext().getContentResolver().openInputStream(Uri.parse(uri))) {
                    bitmap = BitmapFactory.decodeStream(input, null, options);
                }
            } catch (Exception ignored) { }
            Bitmap decoded = bitmap;
            post(() -> { if (uri.equals(target.getTag())) target.setImageBitmap(decoded); });
        });
    }

    void release() { thumbnails.shutdownNow(); }

    private void addChoices(LinearLayout parent, String[] titles, int group) {
        LinearLayout row = row();
        row.setGravity(Gravity.TOP);
        for (int i = 0; i < titles.length; i++) {
            final int index = i;
            LinearLayout choice = column();
            choice.setGravity(Gravity.CENTER);
            int sidePadding = group == 2 ? d(3) : 0;
            choice.setPadding(sidePadding, d(4), sidePadding, d(4));

            choice.setTag(new int[]{group, i});
            choice.setContentDescription((group == 0 ? "比例 " : group == 1 ? "风格 " : "质量 ") + titles[i]);
            choice.setFocusable(true);
            if (group == 1) {
                int[] artwork = {R.drawable.lake_style_default, R.drawable.lake_style_anime,
                        R.drawable.lake_style_realistic, R.drawable.lake_style_scifi};
                ImageView art = new ImageView(getContext()) {
                    @Override protected void onMeasure(int w,int h) {
                        int side=MeasureSpec.getSize(w);
                        setMeasuredDimension(side,side);
                    }
                    @Override protected void onDraw(Canvas canvas) {
                        super.onDraw(canvas);
                        if (!isSelected()) return;
                        float x=getWidth()-d(14), y=d(14);
                        canvas.drawCircle(x,y,d(10),whitePaint);
                        canvas.drawCircle(x,y,d(9),greenPaint);
                        canvas.drawLine(x-d(4),y,x-d(1),y+d(3),whitePaint);
                        canvas.drawLine(x-d(1),y+d(3),x+d(5),y-d(4),whitePaint);
                    }
                };
                art.setScaleType(ImageView.ScaleType.CENTER_CROP);
                art.setImageResource(artwork[i]);
                art.setBackground(Lake.shape(getContext(),Lake.SOFT,14,0));
                art.setClipToOutline(true);
                choice.addView(art,new LayoutParams(-1,-2));
            }
            TextView title = label(titles[i], group == 1 ? 12 : 14);
            if (group == 0) {
                title.setMaxLines(1);
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    title.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_SP);
                }
            }
            title.setGravity(Gravity.CENTER);
            choice.addView(title, new LayoutParams(-1, d(24)));
            choice.setOnClickListener(v -> {
                if (group == 0) ratioIndex = index;
                else if (group == 1) styleIndex = index;
                else qualityIndex = index;
                updateSelection();
            });
            choices.add(choice);
            LayoutParams params = new LayoutParams(0, group == 1 ? -2 : d(42), 1);
            if (i > 0) params.setMarginStart(d(group == 0 ? 5 : 9));
            row.addView(choice, params);
        }
        parent.addView(row, new LayoutParams(-1, -2));
        updateSelection();
    }

    private void updateSelection() {
        for (View choice : choices) {
            int[] tag = (int[]) choice.getTag();
            boolean selected = tag[1] == (tag[0] == 0 ? ratioIndex : tag[0] == 1 ? styleIndex : qualityIndex);
            choice.setSelected(selected);
            if (tag[0] == 1) ((ViewGroup) choice).getChildAt(0).setSelected(selected);
            TextView title = (TextView) ((ViewGroup) choice).getChildAt(((ViewGroup) choice).getChildCount() - 1);
            title.setTextColor(selected ? Lake.GREEN : Lake.MUTED);
            title.setTypeface(null, selected
                    ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            if (tag[0] != 1) choice.setBackground(Lake.shape(getContext(),
                    selected ? 0xffd9ece1 : 0xffeeefea,13,selected ? Lake.GREEN : 0));
        }
    }

    private LinearLayout panel(LinearLayout parent, String title) {
        LinearLayout panel = section(title);
        LayoutParams params = new LayoutParams(-1, -2);
        if (parent.getChildCount() > 0) params.topMargin = d(10);
        parent.addView(panel, params);
        return panel;
    }

    private LinearLayout section(String title) {
        LinearLayout panel = column();
        if (title != null) panel.addView(heading(title),new LayoutParams(-1,d(34)));
        return panel;
    }

    private TextView heading(String title) {
        TextView view = label(title,15);
        view.setTypeface(null,android.graphics.Typeface.BOLD);
        return view;
    }

    private LinearLayout column() { LinearLayout v = new LinearLayout(getContext()); v.setOrientation(VERTICAL); return v; }
    private LinearLayout row() { LinearLayout v = new LinearLayout(getContext()); v.setOrientation(HORIZONTAL); v.setGravity(Gravity.CENTER_VERTICAL); v.setBaselineAligned(false); return v; }
    private TextView label(String text, float size) {
        TextView view = new TextView(getContext());
        view.setText(text); view.setTextColor(Lake.INK); view.setGravity(Gravity.CENTER_VERTICAL);
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(size));
        return view;
    }
    private Button button(String text) {
        Button button = new Button(getContext());
        button.setText(text); button.setTextColor(Lake.GREEN); button.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(13));
        button.setAllCaps(false); button.setMinWidth(0); button.setMinimumWidth(0);
        button.setMinHeight(0); button.setMinimumHeight(0); button.setPadding(d(6), 0, d(6), 0);
        button.setBackgroundColor(Color.TRANSPARENT);
        return button;
    }
    private int d(float value) { return Lake.dp(getContext(), value); }
    private float sp(float value) { return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,value,getResources().getDisplayMetrics()); }
}
