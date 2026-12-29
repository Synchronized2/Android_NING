package cloud.pcie.openaiq;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.net.Uri;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import androidx.recyclerview.widget.RecyclerView;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.io.File;
import java.io.InputStream;

final class MessageAdapter extends RecyclerView.Adapter<MessageAdapter.Holder> {
    interface Actions {
        void onRetry(int position);
        void onOpenImage(ChatMessage message);
        void onDownloadImage(ChatMessage message);
        void onDrawFrom(ChatMessage message);
        void onDelete(ChatMessage message);
        void onSpeak(ChatMessage message);
        boolean isSpeaking(ChatMessage message);
    }

    private final Context context;
    private final List<ChatMessage> messages;
    private final Actions actions;

    MessageAdapter(Context context, List<ChatMessage> messages, Actions actions) {
        this.context = context;
        this.messages = messages;
        this.actions = actions;
    }

    static final class Holder extends RecyclerView.ViewHolder {
        TextView text;
        String id;
        Holder(LinearLayout row) { super(row); }
    }

    @Override public int getItemCount() { return messages.size(); }

    @Override public Holder onCreateViewHolder(ViewGroup parent, int type) {
        LinearLayout row = new LinearLayout(context);
        row.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
        return new Holder(row);
    }

    @Override public void onBindViewHolder(Holder holder, int position, List<Object> payloads) {
        ChatMessage message = messages.get(position);
        if (!payloads.isEmpty() && holder.text != null && message.id.equals(holder.id)) {
            holder.text.setText(message.content);
        } else onBindViewHolder(holder, position);
    }

    @Override public void onBindViewHolder(Holder holder, int position) {
        ChatMessage message = messages.get(position);
        holder.id = message.id;
        holder.text = null;
        LinearLayout row = (LinearLayout) holder.itemView;
        row.removeAllViews();
        boolean user = ChatMessage.ROLE_USER.equals(message.role);

        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(rd(14), rd(5), rd(14), rd(5));
        row.setGravity((user ? Gravity.END : Gravity.START) | Gravity.TOP);

        LinearLayout bubble = new LinearLayout(context);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setPadding(rd(14), rd(11), rd(14), rd(11));
        int rowWidth = row.getWidth() > 0 ? row.getWidth()
                : row.getResources().getDisplayMetrics().widthPixels;
        int contentMaxWidth = Math.max(1, (int)(rowWidth*.87f) - bubble.getPaddingLeft() - bubble.getPaddingRight());
        bubble.setBackground(Lake.bubble(context, user));
        bindDeleteOnLongPress(bubble, message);

        String displayContent = message.content;
        if (message.hasImage() && !message.hasGeneratedImage()) {
            String imageLabel = context.getString(
                    R.string.image_attached,
                    message.imageName.isEmpty()
                            ? context.getString(R.string.image)
                            : message.imageName);
            displayContent = displayContent.isEmpty()
                    ? imageLabel
                    : imageLabel + "\n" + displayContent;
        }
        if (displayContent.isEmpty() && !message.hasGeneratedImage()) {
            displayContent = "...";
        }
        if (!displayContent.isEmpty()) {
            TextView text = new TextView(context);
            text.setTextSize(TypedValue.COMPLEX_UNIT_PX, DesignScale.referenceSp(context, 16));
            text.setIncludeFontPadding(true);
            text.setTextIsSelectable(true);
            text.setLineSpacing(0, 1.08f);
            text.setTextColor(user ? 0xffffffff : message.error ? 0xffa03b2a : Lake.INK);
            text.setTypeface(
                    Typeface.DEFAULT,
                    message.error ? Typeface.ITALIC : Typeface.NORMAL);
            text.setMaxWidth(Math.min(Math.round(rowWidth * 0.78f), contentMaxWidth));
            text.setText(displayContent);
            holder.text = text;
            bubble.addView(text);
        }

        if (message.hasGeneratedImage()) {
            int imageWidth = Math.min(sx(936), contentMaxWidth);
            int imageHeight = sx(600);
            ImageView image = new ImageView(context);
            image.setContentDescription(context.getString(R.string.generated_image));
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setAdjustViewBounds(true);
            image.setBackgroundColor(context.getColor(R.color.bg));
            ChatImages.load(image, Uri.parse(message.imageUri), imageWidth, sx(1050), bitmap -> {
                if (image.getLayoutParams() != null) image.getLayoutParams().height = Math.max(sx(400), Math.min(sx(1050),
                        Math.round(imageWidth * bitmap.getHeight() / (float) bitmap.getWidth())));
                image.setImageBitmap(bitmap);
                image.requestLayout();
            });
            image.setOnClickListener(view -> actions.onOpenImage(message));
            bindDeleteOnLongPress(image, message);
            LinearLayout.LayoutParams imageParams = new LinearLayout.LayoutParams(imageWidth, imageHeight);
            if (!displayContent.isEmpty() || !message.meta.isEmpty()) {
                imageParams.topMargin = sx(16);
            }
            bubble.addView(image, imageParams);

            LinearLayout imageActions = new LinearLayout(context);
            imageActions.setGravity(Gravity.END);
            imageActions.setOrientation(LinearLayout.HORIZONTAL);
            imageActions.addView(actionButton(
                    R.string.view_image,
                    view -> actions.onOpenImage(message)));
            imageActions.addView(actionButton(
                    R.string.download,
                    view -> actions.onDownloadImage(message)));
            bubble.addView(imageActions, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        if (message.error && message.retryable) {
            Button retry = actionButton(R.string.retry, view -> actions.onRetry(holder.getBindingAdapterPosition()));
            LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    rd(40));
            retryParams.gravity = Gravity.END;
            bubble.addView(retry, retryParams);
        }

        boolean speakable = !message.hasGeneratedImage() && message.isSpeakable();
        LinearLayout stack = new LinearLayout(context);
        stack.setOrientation(LinearLayout.VERTICAL);
        stack.addView(bubble,new LinearLayout.LayoutParams(-2,-2));
        if (!message.meta.isEmpty() || speakable) {
            LinearLayout footer = new LinearLayout(context);
            footer.setGravity((user ? Gravity.END : Gravity.START) | Gravity.CENTER_VERTICAL);
            footer.setOrientation(LinearLayout.HORIZONTAL);
            if (!message.meta.isEmpty()) {
                TextView meta = new TextView(context);
                meta.setText(message.meta);
                meta.setTextSize(TypedValue.COMPLEX_UNIT_PX, DesignScale.referenceSp(context, 11.52f));
                meta.setTextColor(Lake.MUTED);
                meta.setIncludeFontPadding(false);
                meta.setMaxWidth(Math.max(rd(80),contentMaxWidth-rd(154)));
                meta.setMaxLines(2);
                footer.addView(meta);
            }
            if (speakable) {
                boolean speaking = actions.isSpeaking(message);
                footer.addView(iconButton(
                        speaking ? R.drawable.ic_stop : R.drawable.ic_speak,
                        speaking ? R.string.stop_speaking : R.string.speak,
                        R.color.accent, view -> actions.onSpeak(message)));
                Button draw = actionButton("用这段画图",v -> actions.onDrawFrom(message));
                draw.setBackgroundColor(0);
                footer.addView(draw,new LinearLayout.LayoutParams(-2,rd(40)));
            }
            LinearLayout.LayoutParams footerParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            footerParams.topMargin = sx(9.6f);
            stack.addView(footer, footerParams);
        }

        row.addView(stack, new LinearLayout.LayoutParams(-2,-2));
    }

    private int rd(float referenceDp) {
        return DesignScale.referenceDp(context, referenceDp);
    }

    private Button actionButton(int textResource, View.OnClickListener listener) {
        return actionButton(context.getString(textResource),listener);
    }

    private Button actionButton(String textResource, View.OnClickListener listener) {
        Button button = new Button(context);
        button.setText(textResource);
        button.setTextColor(Lake.GREEN);
        button.setTextSize(13);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setPadding(sx(20), 0, sx(20), 0);
        button.setBackground(Lake.shape(context,Lake.SOFT,12,0));
        button.setOnClickListener(listener);
        button.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                sx(56)));
        return button;
    }

    private ImageButton iconButton(
            int iconResource,
            int descriptionResource,
            int tintResource,
            View.OnClickListener listener) {
        ImageButton button = new ImageButton(context);
        button.setImageResource(iconResource);
        button.setColorFilter(Lake.GREEN);
        button.setContentDescription(context.getString(descriptionResource));
        android.util.TypedValue selectable = new android.util.TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, selectable, true);
        button.setBackgroundResource(selectable.resourceId);
        button.setPadding(sx(16.8f), sx(16.8f), sx(16.8f), sx(16.8f));
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(rd(40), rd(40));
        params.setMarginStart(sx(12));
        button.setLayoutParams(params);
        return button;
    }

    private void bindDeleteOnLongPress(View view, ChatMessage message) {
        view.setOnLongClickListener(target -> {
            target.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            actions.onDelete(message);
            return true;
        });
    }

    private int sx(float designPixels) {
        return DesignScale.px(context, designPixels);
    }
}
