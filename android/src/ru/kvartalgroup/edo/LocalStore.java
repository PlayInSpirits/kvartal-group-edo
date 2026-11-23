package ru.kvartalgroup.edo;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;

final class LocalStore extends SQLiteOpenHelper {
    private static final SecureRandom RANDOM = new SecureRandom();

    LocalStore(Context context) {
        super(context, "local-edo.db", null, 1);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE local_document (id TEXT PRIMARY KEY, metadata TEXT NOT NULL, pdf BLOB NOT NULL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        throw new IllegalStateException("Unsupported local database version");
    }

    JSONObject list() throws Exception {
        JSONArray items = new JSONArray();
        try (Cursor rows = getReadableDatabase().rawQuery("SELECT metadata FROM local_document ORDER BY rowid DESC", null)) {
            while (rows.moveToNext()) items.put(summary(new JSONObject(rows.getString(0))));
        }
        return new JSONObject().put("mode", "local").put("documents", items);
    }

    JSONObject create(String id, String title, String recipient, String phone, byte[] pdf) throws Exception {
        if (pdf.length < 8 || !new String(pdf, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
            throw new Api.ApiException("Выберите документ в формате PDF.");
        }
        String digits = phone.replaceAll("[+ ()-]", "");
        JSONObject doc = new JSONObject().put("id", id).put("title", title).put("recipient", recipient)
                .put("phone", "+7" + digits.substring(1)).put("created", System.currentTimeMillis())
                .put("sha256", digest(pdf)).put("status", "pending").put("local", true);
        ContentValues values = new ContentValues();
        values.put("id", id);
        values.put("metadata", doc.toString());
        values.put("pdf", pdf);
        getWritableDatabase().insertOrThrow("local_document", null, values);
        return summary(doc);
    }

    String issue(String id) throws Exception {
        JSONObject doc = document(id);
        if (!"pending".equals(doc.optString("status"))) throw new Api.ApiException("Документ уже подтверждён.");
        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        String nonce = Base64.encodeToString(salt, Base64.NO_WRAP);
        doc.put("nonce", nonce).put("digest", digest((nonce + code).getBytes(StandardCharsets.UTF_8)))
                .put("expires", System.currentTimeMillis() + 24 * 60 * 60 * 1000L).put("attempts", 0);
        save(doc);
        return code;
    }

    JSONObject confirm(String id, String code) throws Exception {
        JSONObject doc = document(id);
        if (!"pending".equals(doc.optString("status")) || doc.optLong("expires") <= System.currentTimeMillis()
                || doc.optInt("attempts") >= 5 || doc.isNull("digest")) {
            throw new Api.ApiException("Запросите и отправьте новый код.");
        }
        String hash = digest((doc.getString("nonce") + code).getBytes(StandardCharsets.UTF_8));
        if (!MessageDigest.isEqual(hash.getBytes(StandardCharsets.US_ASCII),
                doc.getString("digest").getBytes(StandardCharsets.US_ASCII))) {
            doc.put("attempts", doc.optInt("attempts") + 1);
            save(doc);
            throw new Api.ApiException("Код не совпадает.");
        }
        doc.put("status", "signed").put("signed", System.currentTimeMillis());
        doc.remove("digest");
        doc.remove("nonce");
        save(doc);
        return summary(doc);
    }

    byte[] download(String path) throws Exception {
        String[] parts = path.split("/");
        String id = parts[3];
        if ("evidence".equals(parts[4])) {
            JSONObject doc = document(id);
            if (!"signed".equals(doc.optString("status"))) throw new Api.ApiException("Ожидается подтверждение.");
            return new JSONObject().put("method", "manual_sms_reply")
                    .put("record", summary(doc)).toString(2).getBytes(StandardCharsets.UTF_8);
        }
        try (Cursor row = getReadableDatabase().rawQuery("SELECT length(pdf) FROM local_document WHERE id=?", new String[]{id})) {
            if (!row.moveToFirst()) throw new Api.ApiException("Документ не найден.");
            byte[] output = new byte[row.getInt(0)];
            for (int offset = 0; offset < output.length;) {
                try (Cursor chunk = getReadableDatabase().rawQuery("SELECT substr(pdf,?,?) FROM local_document WHERE id=?",
                        new String[]{String.valueOf(offset + 1), "262144", id})) {
                    chunk.moveToFirst();
                    byte[] bytes = chunk.getBlob(0);
                    System.arraycopy(bytes, 0, output, offset, bytes.length);
                    offset += bytes.length;
                }
            }
            return output;
        }
    }

    private JSONObject document(String id) throws Exception {
        try (Cursor row = getReadableDatabase().rawQuery("SELECT metadata FROM local_document WHERE id=?", new String[]{id})) {
            if (!row.moveToFirst()) throw new Api.ApiException("Документ не найден.");
            return new JSONObject(row.getString(0));
        }
    }

    private void save(JSONObject doc) throws Exception {
        ContentValues values = new ContentValues();
        values.put("metadata", doc.toString());
        getWritableDatabase().update("local_document", values, "id=?", new String[]{doc.getString("id")});
    }

    private static JSONObject summary(JSONObject doc) throws Exception {
        JSONObject summary = new JSONObject(doc.toString());
        for (String key : new String[]{"nonce", "digest", "attempts"}) summary.remove(key);
        return summary;
    }

    private static String digest(byte[] value) throws Exception {
        byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value);
        StringBuilder hex = new StringBuilder(64);
        for (byte b : bytes) hex.append(Character.forDigit((b & 255) / 16, 16)).append(Character.forDigit(b & 15, 16));
        return hex.toString();
    }
}
