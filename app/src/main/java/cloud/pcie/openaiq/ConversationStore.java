package cloud.pcie.openaiq;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import androidx.room.Room;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import cloud.pcie.openaiq.HistoryDatabase.*;

final class ConversationStore {
    static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static HistoryDatabase shared;
    private final HistoryDatabase db;
    private final Queries dao;
    private final Context context;
    private final AtomicFile legacy;
    private volatile boolean ready;

    private static synchronized HistoryDatabase open(Context context) {
        if (shared == null) shared = Room.databaseBuilder(context.getApplicationContext(),
                HistoryDatabase.class, "ning-history.db").addMigrations(HistoryDatabase.FROM_1).build();
        return shared;
    }

    ConversationStore(Context context) {
        this(context, open(context), new File(context.getFilesDir(), "conversation_history.json"));
    }

    ConversationStore(Context context, HistoryDatabase db, File file) {
        this.context = context.getApplicationContext();
        this.db = db;
        this.dao = db.queries();
        legacy = new AtomicFile(file);
    }

    static final class Summary {
        final String id;
        final String title;
        final String preview;
        final int messageCount;
        final long updatedAt;
        final boolean active;

        Summary(String id, String title, String preview, int messageCount, long updatedAt, boolean active) {
            this.id = id;
            this.title = title;
            this.preview = preview;
            this.messageCount = messageCount;
            this.updatedAt = updatedAt;
            this.active = active;
        }
    }

    // State is the migration marker. A failed import rolls back everything, including the marker.
    private void init() {
        if (ready) return;
        db.runInTransaction(() -> {
            if (dao.state() != null) return;
            State state = new State();
            File file = legacy.getBaseFile();
            try {
                if (file.exists() || new File(file.getPath() + ".bak").exists()) {
                    JSONObject root = new JSONObject(new String(legacy.readFully(), StandardCharsets.UTF_8));
                    if (root.has("conversations")) {
                        JSONArray chats = root.getJSONArray("conversations");
                        for (int i=0; i<chats.length(); i++) {
                            JSONObject chat = chats.getJSONObject(i);
                            String id = chat.getString("id");
                            if (id.isEmpty() || dao.chat(id) != null) throw new IllegalStateException("会话 ID 异常");
                            importChat(id, chat, chat.getJSONArray("messages"));
                        }
                        String active = root.optString("active_id");
                        if (dao.chat(active) != null) state.active = active;
                    } else {
                        String id = newId();
                        importChat(id, root, root.getJSONArray("messages"));
                        if (dao.chat(id) != null) state.active = id;
                    }
                } else {
                    ArrayList<ChatMessage> recovered = recoverGeneratedImages(Collections.emptyList());
                    if (!recovered.isEmpty()) {
                        state.active = newId();
                        write(state.active, recovered, null, null);
                    }
                }
                dao.state(state);
            } catch (Exception failure) {
                throw new IllegalStateException("历史迁移失败，原记录已保留", failure);
            }
        });
        ready = true;
    }

    private void importChat(String id, JSONObject source, JSONArray array) throws Exception {
        List<ChatMessage> messages = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (int i=0; i<array.length(); i++) {
            ChatMessage m = ChatMessage.fromJson(array.getJSONObject(i));
            if (!ids.add(m.id)) throw new IllegalStateException("消息 ID 重复");
            messages.add(m);
        }
        if (messages.isEmpty()) return;
        write(id, messages, null, null);
        Chat chat = dao.chat(id);
        chat.title = source.optString("title", chat.title);
        chat.created = source.optLong("created_at", chat.created);
        chat.updated = source.optLong("updated_at", chat.updated);
        dao.put(chat);
    }

    private static ChatMessage decode(Entry entry) {
        try { return ChatMessage.fromJson(new JSONObject(entry.payload)); }
        catch (Exception e) { throw new IllegalStateException("无法读取历史消息", e); }
    }

    private static Entry entry(String chat, ChatMessage message, int position) {
        Entry row = new Entry();
        row.chat = chat;
        row.id = message.id;
        row.position = position;
        row.image = message.hasGeneratedImage() ? message.imageUri : null;
        row.body = message.content;
        try { row.payload = message.toJson().toString(); }
        catch (Exception e) { throw new IllegalStateException(e); }
        return row;
    }

    String activeConversationId() { init(); return dao.state().active; }

    ArrayList<ChatMessage> load() { return load(activeConversationId()); }

    ArrayList<ChatMessage> load(String id) {
        init();
        ArrayList<ChatMessage> result = new ArrayList<>();
        for (Entry row : dao.messages(id)) result.add(decode(row));
        return result;
    }

    ChatMessage findMessage(String chat, String id) {
        init();
        Entry row = dao.find(chat, id);
        return row == null ? null : decode(row);
    }

    boolean updateMessage(String chat, ChatMessage message) {
        init();
        return db.runInTransaction(() -> {
            Entry row = dao.find(chat, message.id);
            Chat parent = dao.chat(chat);
            if (row == null || parent == null) return false;
            dao.put(entry(chat, message, row.position));
            if (row.position == parent.count - 1) parent.preview = preview(Collections.singletonList(message));
            parent.updated = System.currentTimeMillis();
            dao.put(parent);
            return true;
        });
    }

    // A session owns its ID. A late reply can never switch the selected conversation.
    void save(String id, List<ChatMessage> messages, boolean create, String editingImage) {
        init();
        db.runInTransaction(() -> {
            if (!create && dao.chat(id) == null) return;
            if (messages.isEmpty()) { remove(id); return; }
            write(id, messages, dao.chat(id), editingImage);
            if (create) select(id);
        });
    }

    private void write(String id, List<ChatMessage> messages, Chat parent, String editingImage) {
        Map<String, Entry> previous = new HashMap<>();
        if (parent != null) for (Entry row : dao.messages(id)) previous.put(row.id, row);
        long now = System.currentTimeMillis();
        if (parent == null) {
            parent = new Chat();
            parent.id = id;
            parent.created = now;
            parent.title = autoTitle(messages);
        }
        parent.count = messages.size();
        parent.updated = now;
        parent.preview = preview(messages);
        for (int i=0; i<messages.size(); i++) {
            ChatMessage message = messages.get(i);
            Entry old = previous.remove(message.id);
            if (old != null && ChatMessage.MODE_IMAGE.equals(message.mode)
                    && !message.id.equals(editingImage) && ChatMessage.MODE_IMAGE.equals(decode(old).mode)) {
                // The service owns the image response throughout retries and completion.
                if (ChatMessage.ROLE_ASSISTANT.equals(message.role)) {
                    if (old.position != i) { old.position = i; dao.put(old); }
                    if (i == messages.size()-1) parent.preview = preview(Collections.singletonList(decode(old)));
                    continue;
                }
            }
            Entry next = entry(id, message, i);
            if (old == null || old.position != i || !old.payload.equals(next.payload)) dao.put(next);
        }
        for (String obsolete : previous.keySet()) dao.delete(id, obsolete);
        dao.put(parent);
    }

    void createConversation() { init(); select(""); }

    private void select(String id) {
        State state = new State();
        state.active = id;
        dao.state(state);
    }

    boolean selectConversation(String id) {
        init();
        return db.runInTransaction(() -> {
            if (dao.chat(id) == null) return false;
            select(id);
            return true;
        });
    }

    boolean renameConversation(String id, String title) {
        init();
        return db.runInTransaction(() -> {
            Chat chat = dao.chat(id);
            String clean = cleanLine(title, 40);
            if (chat == null || clean.isEmpty()) return false;
            chat.title = clean;
            dao.put(chat);
            return true;
        });
    }

    private void remove(String id) {
        dao.clear(id);
        dao.remove(id);
        if (id.equals(dao.state().active)) select("");
    }

    void deleteConversation(String id) { init(); db.runInTransaction(() -> remove(id)); }

    List<Summary> list(int offset, int limit) {
        return list("", offset, limit);
    }

    List<Summary> list(String query, int offset, int limit) {
        String active = activeConversationId();
        List<Summary> result = new ArrayList<>();
        for (Chat chat : (query.isEmpty() ? dao.page(offset, limit) : dao.search(query, offset, limit))) result.add(new Summary(chat.id, chat.title,
                chat.preview, chat.count, chat.updated, chat.id.equals(active)));
        return result;
    }

    Set<String> linkedImages() {
        init();
        return new HashSet<>(dao.linkedImages());
    }

    ArrayList<ChatMessage> generatedImages() {
        init();
        ArrayList<ChatMessage> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Entry entry : dao.images()) if (seen.add(entry.image)) result.add(decode(entry));
        return result;
    }

    private ArrayList<ChatMessage> recoverGeneratedImages(List<ChatMessage> messages) {
        ArrayList<ChatMessage> recovered = new ArrayList<>();
        File directory = new File(context.getFilesDir(), "generated_images");
        File[] files = directory.listFiles(f -> f.isFile() && !f.getName().endsWith(".part"));
        if (files == null || files.length == 0) {
            return recovered;
        }
        Set<String> knownPaths = new HashSet<>();
        collectKnownPaths(messages, knownPaths);
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (File file : files) {
            try {
                if (knownPaths.contains(file.getCanonicalPath())) {
                    continue;
                }
            } catch (Exception ignored) {
                continue;
            }
            ChatMessage message = new ChatMessage(
                    ChatMessage.ROLE_ASSISTANT,
                    context.getString(R.string.recovered_generated_image));
            message.mode = ChatMessage.MODE_IMAGE;
            message.imageUri = Uri.fromFile(file).toString();
            message.imageMime = mimeFor(file.getName());
            message.imageName = file.getName();
            message.generatedImage = true;
            recovered.add(message);
        }
        return recovered;
    }

    private static void collectKnownPaths(List<ChatMessage> messages, Set<String> knownPaths) {
        for (ChatMessage message : messages) {
            if (!message.hasGeneratedImage()) {
                continue;
            }
            try {
                Uri uri = Uri.parse(message.imageUri);
                if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
                    knownPaths.add(new File(uri.getPath()).getCanonicalPath());
                }
            } catch (Exception ignored) {
                // Ignore inaccessible historic image URIs.
            }
        }
    }

    private static String autoTitle(List<ChatMessage> messages) {
        for (ChatMessage message : messages) {
            if (ChatMessage.ROLE_USER.equals(message.role) && !message.content.trim().isEmpty()) {
                return cleanLine(message.content, 24);
            }
        }
        return "新对话";
    }

    private static String preview(List<ChatMessage> messages) {
        for (int index = messages.size() - 1; index >= 0; index--) {
            ChatMessage message = messages.get(index);
            String value = message.content == null ? "" : message.content;
            if (value.trim().isEmpty()) {
                value = message.imagePrompt == null ? "" : message.imagePrompt;
            }
            if (!value.trim().isEmpty()) {
                return cleanLine(value, 60);
            }
        }
        return "暂无消息";
    }

    private static String cleanLine(String value, int maximumLength) {
        String clean = value == null ? "" : value.replaceAll("\\s+", " ").trim();
        return clean.length() > maximumLength ? clean.substring(0, maximumLength) : clean;
    }

    static String newId() {
        return "chat-" + UUID.randomUUID();
    }

    private static String mimeFor(String name) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        return "image/png";
    }
}
