/*
 * Gappa Chat (mr100): the chats on this phone. The relay deletes a message once every phone has it, so this is the
 * only copy of the history. One table of messages; the chat list and read marks live in ChatStore (preferences).
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.chat;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

final class ChatDb extends SQLiteOpenHelper {
    /** STUCK (mr109): the relay refused it for good (too long, chat gone); not retried until tapped. */
    static final int SENDING = 0, SENT = 1, FAILED = 2, STUCK = 3;

    /** One message. lang = the language it was written in; en / mr = its text in each language. */
    static final class Msg {
        long row;
        String chat = "", cid = "", sender = "", at = "", kind = "text", lang = "en", text = "", en = "", mr = "", via = "";
        long seq;
        boolean mine;
        int state = SENT;
        long time;

        /** What this phone's owner reads: their language's version, else the original. */
        String shown(String myLang) {
            if (myLang.equals(lang)) return text;
            String t = "mr".equals(myLang) ? mr : en;
            return t == null || t.trim().isEmpty() ? text : t;
        }

        /** True when the reader sees a translation (so the original can be shown under it). */
        boolean translated(String myLang) {
            return !myLang.equals(lang) && !shown(myLang).equals(text);
        }

        /** The translation the reader of the OTHER language gets (shown under my own messages). */
        String otherSide() {
            return "mr".equals(lang) ? en : mr;
        }

        static Msg fromServer(String chat, JSONObject j, String me) {
            Msg m = new Msg();
            m.chat = chat;
            m.seq = j.optLong("seq");
            m.cid = j.optString("cid");
            m.sender = j.optString("from");
            m.at = j.optString("at");
            m.kind = j.optString("kind", "text");
            m.lang = j.optString("lang", "en");
            m.text = j.optString("text");
            JSONObject tr = j.optJSONObject("tr");
            if (tr != null) {
                m.en = tr.optString("en");
                m.mr = tr.optString("mr");
            }
            if ("en".equals(m.lang)) m.en = m.text;
            else m.mr = m.text;
            m.via = j.optString("via");
            m.mine = me.equals(m.sender);
            m.state = SENT;
            m.time = System.currentTimeMillis();
            return m;
        }
    }

    private static ChatDb instance;

    static synchronized ChatDb get(Context c) {
        if (instance == null) instance = new ChatDb(c.getApplicationContext());
        return instance;
    }

    private ChatDb(Context c) {
        super(c, "gappa_chat.db", null, 2);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE msg (row INTEGER PRIMARY KEY AUTOINCREMENT, chat TEXT NOT NULL, seq INTEGER NOT NULL DEFAULT 0, cid TEXT NOT NULL,"
                + " sender TEXT NOT NULL, at TEXT, kind TEXT, lang TEXT, text TEXT, en TEXT, mr TEXT, via TEXT, mine INTEGER, state INTEGER, time INTEGER,"
                + " UNIQUE(chat, sender, cid))");
        db.execSQL("CREATE INDEX msg_chat ON msg(chat, row)");
        gone(db);
    }

    /** mr112: messages deleted one by one on this phone ("Delete for me"): the relay may hand them over again, they stay gone. */
    private static void gone(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS gone (chat TEXT NOT NULL, sender TEXT NOT NULL, cid TEXT NOT NULL, time INTEGER, UNIQUE(chat, sender, cid))");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) gone(db);
    }

    private static ContentValues values(Msg m) {
        ContentValues v = new ContentValues();
        v.put("chat", m.chat);
        v.put("seq", m.seq);
        v.put("cid", m.cid);
        v.put("sender", m.sender);
        v.put("at", m.at);
        v.put("kind", m.kind);
        v.put("lang", m.lang);
        v.put("text", m.text);
        v.put("en", m.en);
        v.put("mr", m.mr);
        v.put("via", m.via);
        v.put("mine", m.mine ? 1 : 0);
        v.put("state", m.state);
        v.put("time", m.time);
        return v;
    }

    /** A message from the relay: added, or (my own, sent from here) given its number. True when it is new here. */
    synchronized boolean putFromServer(Msg m) {
        SQLiteDatabase db = getWritableDatabase();
        try (Cursor c = db.query("msg", new String[]{"row"}, "chat=? AND sender=? AND cid=?", new String[]{m.chat, m.sender, m.cid}, null, null, null)) {
            if (c.moveToFirst()) {
                ContentValues v = new ContentValues();
                v.put("seq", m.seq);
                v.put("at", m.at);
                v.put("state", SENT);
                db.update("msg", v, "row=?", new String[]{String.valueOf(c.getLong(0))});
                return false;
            }
        }
        try (Cursor c = db.query("gone", new String[]{"cid"}, "chat=? AND sender=? AND cid=?", new String[]{m.chat, m.sender, m.cid}, null, null, null)) {
            if (c.moveToFirst()) return false;   // mr112: deleted here on purpose: never comes back
        }
        m.row = db.insertOrThrow("msg", null, values(m));   // mr109: a failed save must not be acked
        return true;
    }

    synchronized long add(Msg m) {
        m.row = getWritableDatabase().insertOrThrow("msg", null, values(m));
        return m.row;
    }

    synchronized void setState(long row, int state, long seq, String at) {
        ContentValues v = new ContentValues();
        v.put("state", state);
        if (seq > 0) v.put("seq", seq);
        if (at != null) v.put("at", at);
        getWritableDatabase().update("msg", v, "row=?", new String[]{String.valueOf(row)});
    }

    /** A missing translation made on this phone after the message arrived. */
    synchronized void setTranslation(long row, String lang, String text, String via) {
        ContentValues v = new ContentValues();
        v.put("mr".equals(lang) ? "mr" : "en", text);
        if (via != null && !via.isEmpty()) v.put("via", via);   // mr112: the tag shows what made the text on this phone
        getWritableDatabase().update("msg", v, "row=?", new String[]{String.valueOf(row)});
    }

    private static Msg read(Cursor c) {
        Msg m = new Msg();
        m.row = c.getLong(c.getColumnIndexOrThrow("row"));
        m.chat = c.getString(c.getColumnIndexOrThrow("chat"));
        m.seq = c.getLong(c.getColumnIndexOrThrow("seq"));
        m.cid = c.getString(c.getColumnIndexOrThrow("cid"));
        m.sender = c.getString(c.getColumnIndexOrThrow("sender"));
        m.at = nz(c.getString(c.getColumnIndexOrThrow("at")));
        m.kind = nz(c.getString(c.getColumnIndexOrThrow("kind")));
        m.lang = nz(c.getString(c.getColumnIndexOrThrow("lang")));
        m.text = nz(c.getString(c.getColumnIndexOrThrow("text")));
        m.en = nz(c.getString(c.getColumnIndexOrThrow("en")));
        m.mr = nz(c.getString(c.getColumnIndexOrThrow("mr")));
        m.via = nz(c.getString(c.getColumnIndexOrThrow("via")));
        m.mine = c.getInt(c.getColumnIndexOrThrow("mine")) == 1;
        m.state = c.getInt(c.getColumnIndexOrThrow("state"));
        m.time = c.getLong(c.getColumnIndexOrThrow("time"));
        return m;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /** The newest messages of a chat, oldest first. */
    synchronized List<Msg> messages(String chat, int limit) {
        List<Msg> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("msg", null, "chat=?", new String[]{chat}, null, null, "row DESC", String.valueOf(limit))) {
            while (c.moveToNext()) out.add(0, read(c));
        }
        return out;
    }

    synchronized Msg last(String chat) {
        try (Cursor c = getReadableDatabase().query("msg", null, "chat=?", new String[]{chat}, null, null, "row DESC", "1")) {
            return c.moveToFirst() ? read(c) : null;
        }
    }

    /** Messages from others with a number above seq (unread count). */
    synchronized int countAfter(String chat, long seq) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM msg WHERE chat=? AND mine=0 AND seq>?", new String[]{chat, String.valueOf(seq)})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    /** My messages not yet accepted by the relay (sending or failed), oldest first. */
    synchronized List<Msg> unsent() {
        List<Msg> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("msg", null, "mine=1 AND state!=? AND state!=?", new String[]{String.valueOf(SENT), String.valueOf(STUCK)}, null, null, "row ASC")) {
            while (c.moveToNext()) out.add(read(c));
        }
        return out;
    }

    /** mr109: others' text messages in another language with no translation for me yet, newest first. */
    synchronized List<Msg> untranslated(String myLang, long since, int limit) {
        List<Msg> out = new ArrayList<>();
        String col = "mr".equals(myLang) ? "mr" : "en";
        try (Cursor c = getReadableDatabase().query("msg", null,
                "mine=0 AND lang!=? AND (" + col + " IS NULL OR TRIM(" + col + ")='') AND TRIM(text)!='' AND time>?",
                new String[]{myLang, String.valueOf(since)}, null, null, "row DESC", String.valueOf(limit))) {
            while (c.moveToNext()) out.add(read(c));
        }
        return out;
    }

    /** mr113 (review M5): marker and delete happen together or not at all. False = nothing was deleted. */
    synchronized boolean delete(long row) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            try (Cursor c = db.query("msg", new String[]{"chat", "sender", "cid"}, "row=?", new String[]{String.valueOf(row)}, null, null, null)) {
                if (c.moveToFirst()) {
                    ContentValues v = new ContentValues();
                    v.put("chat", c.getString(0));
                    v.put("sender", c.getString(1));
                    v.put("cid", c.getString(2));
                    v.put("time", System.currentTimeMillis());
                    if (db.insertWithOnConflict("gone", null, v, SQLiteDatabase.CONFLICT_IGNORE) == -1 && !isGone(db, c.getString(0), c.getString(1), c.getString(2)))
                        throw new android.database.SQLException("marker not saved");
                }
            }
            db.delete("msg", "row=?", new String[]{String.valueOf(row)});
            prune(db);
            db.setTransactionSuccessful();
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            db.endTransaction();
        }
    }

    private static boolean isGone(SQLiteDatabase db, String chat, String sender, String cid) {
        try (Cursor c = db.query("gone", new String[]{"cid"}, "chat=? AND sender=? AND cid=?", new String[]{chat, sender, cid}, null, null, null)) {
            return c.moveToFirst();
        }
    }

    /** Keeps the marker list small: the relay itself forgets messages after 30 days. */
    private static void prune(SQLiteDatabase db) {
        db.delete("gone", "time<?", new String[]{String.valueOf(System.currentTimeMillis() - 120L * 24 * 3600 * 1000)});
    }

    /**
     * mr112 (review): a deleted chat's messages stay gone too, if the relay hands one over again. mr113 (review M5):
     * in one transaction with the delete; if the markers can't be written (phone full) nothing is deleted and -1
     * comes back, so the person is told instead of the messages quietly coming back later.
     */
    private int deleteWhere(String where, String[] args) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.execSQL("INSERT OR IGNORE INTO gone (chat, sender, cid, time) SELECT chat, sender, cid, " + System.currentTimeMillis()
                    + " FROM msg WHERE cid IS NOT NULL AND cid != ''" + (where == null ? "" : " AND " + where), args == null ? new Object[0] : args);
            int n = db.delete("msg", where, args);
            prune(db);
            db.setTransactionSuccessful();
            return n;
        } catch (Exception e) {
            return -1;
        } finally {
            db.endTransaction();
        }
    }

    /** mr101 (review: chats couldn't be deleted): every message of one chat on this phone, unsent ones included. */
    synchronized int deleteChat(String chat) {
        return deleteWhere("chat=?", new String[]{chat});
    }

    /** mr101: every chat message on this phone. */
    synchronized int deleteAll() {
        return deleteWhere(null, null);
    }

    /** True when my message seq was saved on this phone less than ms ago. */
    synchronized boolean sentWithin(String chat, long seq, long ms) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT time FROM msg WHERE chat=? AND mine=1 AND seq=?", new String[]{chat, String.valueOf(seq)})) {
            return c.moveToFirst() && System.currentTimeMillis() - c.getLong(0) < ms;
        } catch (Exception e) {
            return false;
        }
    }

    /** mr113: the newest of my own messages the relay has in this chat (0 = none): what the ticks are about. */
    synchronized long lastMineSeq(String chat) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT MAX(seq) FROM msg WHERE chat=? AND mine=1", new String[]{chat})) {
            return c.moveToFirst() ? c.getLong(0) : 0;
        } catch (Exception e) {
            return 0;
        }
    }
}
