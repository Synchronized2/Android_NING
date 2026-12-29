package cloud.pcie.openaiq;

import androidx.annotation.NonNull;
import androidx.room.*;
import java.util.List;

@Database(entities = {HistoryDatabase.Chat.class, HistoryDatabase.Entry.class, HistoryDatabase.State.class},
        version = 1, exportSchema = false)
public abstract class HistoryDatabase extends RoomDatabase {
    @Entity(tableName = "chats")
    public static class Chat {
        @PrimaryKey @NonNull public String id = "";
        public String title, preview;
        public long created, updated;
        public int count;
    }

    @Entity(tableName = "messages", primaryKeys = {"chat","id"},
            indices = {@Index({"chat","position"}), @Index("image")})
    public static class Entry {
        @NonNull public String chat = "", id = "";
        public String payload, body, image;
        public int position;
    }

    @Entity(tableName = "state")
    public static class State {
        @PrimaryKey public int key = 1;
        @NonNull public String active = "";
    }

    @Dao
    public interface Queries {
        @Query("SELECT * FROM state LIMIT 1") State state();
        @Insert(onConflict = OnConflictStrategy.REPLACE) void state(State state);
        @Query("SELECT * FROM chats WHERE id=:id") Chat chat(String id);
        @Query("SELECT * FROM chats ORDER BY updated DESC,id LIMIT :limit OFFSET :offset")
        List<Chat> page(int offset, int limit);
        @Query("SELECT * FROM chats WHERE instr(lower(title),lower(:q))>0 OR EXISTS "
                + "(SELECT 1 FROM messages WHERE chat=chats.id AND instr(lower(body),lower(:q))>0) "
                + "ORDER BY updated DESC,id LIMIT :limit OFFSET :offset")
        List<Chat> search(String q, int offset, int limit);
        @Query("SELECT DISTINCT image FROM messages WHERE image IS NOT NULL")
        List<String> linkedImages();
        @Insert(onConflict = OnConflictStrategy.REPLACE) void put(Chat chat);
        @Query("DELETE FROM chats WHERE id=:id") void remove(String id);
        @Query("DELETE FROM messages WHERE chat=:chat") void clear(String chat);
        @Query("DELETE FROM messages WHERE chat=:chat AND id=:id") void delete(String chat, String id);
        @Query("SELECT * FROM messages WHERE chat=:chat ORDER BY position") List<Entry> messages(String chat);
        @Query("SELECT * FROM messages WHERE chat=:chat AND id=:id") Entry find(String chat, String id);
        @Query("SELECT messages.* FROM messages JOIN chats ON chats.id=messages.chat WHERE image IS NOT NULL ORDER BY updated DESC,position DESC")
        List<Entry> images();
        @Insert(onConflict = OnConflictStrategy.REPLACE) void put(Entry entry);
    }

    public abstract Queries queries();
}
