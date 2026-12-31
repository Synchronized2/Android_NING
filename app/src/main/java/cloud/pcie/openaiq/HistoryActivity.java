package cloud.pcie.openaiq;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class HistoryActivity extends Activity {
    private final ArrayList<ConversationStore.Summary> conversations = new ArrayList<>();
    private ConversationStore store;
    private HistoryAdapter adapter;
    private final android.os.Handler searchDelay = new android.os.Handler(android.os.Looper.getMainLooper());

    @Override protected void onDestroy() {
        searchDelay.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_history);
        findViewById(R.id.historyBack).setOnClickListener(v -> finish());
        setResult(RESULT_OK);
        store = new ConversationStore(this);
        ListView list = findViewById(R.id.historyList);
        adapter = new HistoryAdapter();
        list.setAdapter(adapter);
        list.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            public void onScrollStateChanged(android.widget.AbsListView v, int state) {}
            public void onScroll(android.widget.AbsListView v, int first, int visible, int total) {
                if (total > 0 && first + visible >= total - 4) nextPage();
            }
        });
        findViewById(R.id.historyGallery).setOnClickListener(v -> new ArtworkGallery(this, store).show());
        EditText search = findViewById(R.id.historyQuery);
        search.addTextChangedListener(new android.text.TextWatcher() {
            final Runnable update = () -> {
                query = search.getText().toString().trim();
                ((TextView)findViewById(R.id.historyEmpty)).setText(query.isEmpty()
                        ? getString(R.string.history_empty) : "没有匹配的对话");
                refresh();
            };
            public void afterTextChanged(android.text.Editable text) {
                searchDelay.removeCallbacks(update);
                searchDelay.postDelayed(update, 240);
            }
            public void beforeTextChanged(CharSequence s,int a,int b,int c) {}
            public void onTextChanged(CharSequence s,int a,int b,int c) {}
        });
        list.setEmptyView(findViewById(R.id.historyEmpty));
        findViewById(R.id.historyNewButton).setOnClickListener(view -> {
            execute(store::createConversation, this::returnToConversation);
        });
        findViewById(R.id.historySettingsButton).setOnClickListener(
                view -> startActivity(new Intent(this, SettingsActivity.class)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private String query = "";
    private int revision;
    private boolean loading, exhausted;

    private void execute(Runnable action, Runnable after) {
        ConversationStore.IO.execute(() -> {
            try {
                action.run();
                runOnUiThread(() -> { if (!isDestroyed() && !isFinishing()) after.run(); });
            } catch (RuntimeException e) {
                runOnUiThread(() -> {
                    if (!isDestroyed() && !isFinishing())
                        Toast.makeText(this, "读写会话失败，原数据已保留", Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void refresh() {
        revision++;
        loading = exhausted = false;
        conversations.clear();
        adapter.notifyDataSetChanged();
        nextPage();
    }

    private void nextPage() {
        if (loading || exhausted) return;
        int token = revision, offset = conversations.size();
        loading = true;
        ArrayList<ConversationStore.Summary> page = new ArrayList<>();
        String term = query;
        execute(() -> page.addAll(store.list(term, offset, 30)), () -> {
            if (revision != token) return;
            loading = false;
            exhausted = page.size() < 30;
            conversations.addAll(page);
            adapter.notifyDataSetChanged();
        });
    }

    private void openConversation(ConversationStore.Summary conversation) {
        execute(() -> store.selectConversation(conversation.id), this::returnToConversation);
    }

    private void returnToConversation() {
        setResult(RESULT_OK);
        finish();
    }

    private void renameConversation(ConversationStore.Summary conversation) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setHint(R.string.conversation_name_hint);
        input.setText(conversation.title);
        input.setSelection(input.length());
        int padding = Math.round(20 * getResources().getDisplayMetrics().density);
        android.widget.FrameLayout wrapper = new android.widget.FrameLayout(this);
        wrapper.setPadding(padding, 0, padding, 0);
        wrapper.addView(input, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.rename_conversation)
                .setView(wrapper)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.confirm, null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String title = input.getText().toString().trim();
                    if (!title.isEmpty()) {
                        dialog.dismiss();
                        execute(() -> store.renameConversation(conversation.id, title), this::refresh);
                    } else {
                        input.setError(getString(R.string.conversation_name_hint));
                    }
                }));
        dialog.show();
    }

    private void deleteConversation(ConversationStore.Summary conversation) {
        ImageGenerationService.Snapshot imageJob = ImageGenerationService.snapshot(this);
        if (imageJob.running && conversation.id.equals(imageJob.conversationId)) {
            Toast.makeText(this, R.string.stop_before_delete, Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete_conversation)
                .setMessage(R.string.confirm_delete_conversation)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete_message, (dialog, which) -> {
                    execute(() -> store.deleteConversation(conversation.id), this::refresh);
                })
                .show();
    }

    private String formatTime(long timestamp) {
        Date value = new Date(timestamp);
        Date now = new Date();
        SimpleDateFormat day = new SimpleDateFormat("yyyyMMdd", Locale.CHINA);
        if (day.format(value).equals(day.format(now))) {
            return new SimpleDateFormat("HH:mm", Locale.CHINA).format(value);
        }
        return new SimpleDateFormat("M月d日", Locale.CHINA).format(value);
    }

    private final class HistoryAdapter extends ArrayAdapter<ConversationStore.Summary> {
        HistoryAdapter() {
            super(HistoryActivity.this, R.layout.item_conversation, conversations);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                row = LayoutInflater.from(getContext()).inflate(R.layout.item_conversation, parent, false);
            }
            ConversationStore.Summary item = getItem(position);
            if (item == null) {
                return row;
            }
            row.setBackgroundResource(item.active ? R.drawable.lake_selected : R.drawable.lake_card);
            ((TextView) row.findViewById(R.id.conversationTitle)).setText(item.title);
            ((TextView) row.findViewById(R.id.conversationTime)).setText(formatTime(item.updatedAt));
            ((TextView) row.findViewById(R.id.conversationPreview)).setText(item.preview);
            ((TextView) row.findViewById(R.id.conversationCount)).setText(getString(
                    R.string.history_message_count,
                    item.messageCount,
                    item.active ? getString(R.string.history_current) : ""));
            View main = row.findViewById(R.id.conversationRow);
            main.setOnClickListener(view -> openConversation(item));
            Button rename = row.findViewById(R.id.conversationRenameButton);
            rename.setOnClickListener(view -> renameConversation(item));
            Button delete = row.findViewById(R.id.conversationDeleteButton);
            delete.setOnClickListener(view -> deleteConversation(item));
            return row;
        }
    }
}
