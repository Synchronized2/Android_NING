package cloud.pcie.openaiq;

import android.content.Context;
import androidx.room.Room;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

final class UpgradeAudit {
    void run(Context context, Context tests) throws Exception {
        upgrade(context, tests, false);
        upgrade(context, tests, true);
        File file = File.createTempFile("migration", ".json", context.getCacheDir());
        ChatMessage user = new ChatMessage("user","第一条");
        ChatMessage reply = new ChatMessage("assistant","正在生成");
        reply.mode = "image";
        JSONArray messages = new JSONArray().put(user.toJson()).put(reply.toJson());
        JSONObject root = new JSONObject().put("active_id","a").put("conversations",
                new JSONArray().put(new JSONObject().put("id","a").put("messages",messages)));
        write(file, root.toString());
        HistoryDatabase db = Room.inMemoryDatabaseBuilder(context, HistoryDatabase.class).build();
        try {
            ConversationStore store = new ConversationStore(context,db,file);
            check(store.load().size()==2 && store.activeConversationId().equals("a"));
            List<ChatMessage> stale = store.load();
            reply.content = "完成";
            reply.generatedImage = true;
            reply.imageUri = "file:///example.png";
            check(store.updateMessage("a",reply));
            for (int i=0; i<501; i++) store.save("b"+i,Collections.singletonList(user),true,null);
            store.save("a",stale,false,null);
            check(store.activeConversationId().equals("b500") && store.load().size()==1);
            check(store.load("a").get(1).hasGeneratedImage() && store.generatedImages().size()==1);
            check(store.list(0,30).size()==30 && store.list(500,30).size()==2);
            check(store.list("完成",0,30).size()==1 && store.list("%",0,30).isEmpty());
            check(store.list("第一条",30,30).size()==30 && store.linkedImages().contains(reply.imageUri));
            store.renameConversation("a","Alpha_%");
            check(store.list("alpha_%",0,30).size()==1);
            store.deleteConversation("a");
            check(store.linkedImages().isEmpty());
            store.save("a",stale,false,null);
            check(store.load("a").isEmpty());
            check(new ConversationStore(context,db,file).list(0,600).size()==501);
        } finally { db.close(); }
        db = Room.inMemoryDatabaseBuilder(context, HistoryDatabase.class).build();
        try {
            write(file,"{");
            try {
                new ConversationStore(context,db,file).load();
                throw new AssertionError("bad JSON accepted");
            } catch (IllegalStateException expected) { check(db.queries().state()==null && file.length()==1); }
            write(file,new JSONObject().put("messages",messages).toString());
            check(new ConversationStore(context,db,file).load().size()==2);
        } finally { db.close(); file.delete(); }
    }

    private void upgrade(Context context, Context tests, boolean broken) throws Exception {
        String name = "audit-" + UUID.randomUUID() + ".db";
        JSONObject schema;
        try (java.io.InputStream in = tests.getAssets().open("cloud.pcie.openaiq.HistoryDatabase/1.json");
             Scanner scanner = new Scanner(in, "UTF-8").useDelimiter("\\u0000")) {
            schema = new JSONObject(scanner.next()).getJSONObject("database");
        }
        try {
            try (android.database.sqlite.SQLiteDatabase old = context.openOrCreateDatabase(name, 0, null)) {
                JSONArray entities = schema.getJSONArray("entities");
                for (int i=0; i<entities.length(); i++) {
                    JSONObject table = entities.getJSONObject(i);
                    String tableName = table.getString("tableName");
                    old.execSQL(table.getString("createSql").replace("${TABLE_NAME}", tableName));
                    JSONArray indices = table.optJSONArray("indices");
                    for (int j=0; indices != null && j<indices.length(); j++)
                        old.execSQL(indices.getJSONObject(j).getString("createSql").replace("${TABLE_NAME}", tableName));
                }
                old.execSQL("INSERT INTO state VALUES(1,'old')");
                old.execSQL("INSERT INTO chats VALUES('old','title','preview',1,2,1)");
                old.execSQL("INSERT INTO messages VALUES('old','id','{}','text','file:///old.png',0)");
                if (broken) old.execSQL("DROP TABLE messages");
                old.setVersion(1);
            }
            HistoryDatabase db = Room.databaseBuilder(context, HistoryDatabase.class, name)
                    .addMigrations(HistoryDatabase.FROM_1).build();
            try {
                check(db.queries().state().active.equals("old") && !broken);
                check(db.queries().messages("old").get(0).image.equals("file:///old.png"));
                check(db.queries().search("text",0,1).size()==1);
            } catch (IllegalStateException failure) {
                if (!broken) throw failure;
            } finally { db.close(); }
            if (broken) try (android.database.sqlite.SQLiteDatabase old = context.openOrCreateDatabase(name,0,null)) {
                check(old.getVersion()==1);
                check(android.database.DatabaseUtils.longForQuery(old,"SELECT count(*) FROM chats",null)==1);
            }
        } finally { context.deleteDatabase(name); }
    }

    private void write(File file,String body) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) { out.write(body.getBytes(StandardCharsets.UTF_8)); }
    }
    private void check(boolean ok) { if (!ok) throw new AssertionError("history audit failed"); }
}
