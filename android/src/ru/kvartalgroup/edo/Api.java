package ru.kvartalgroup.edo;

import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;

final class Api {
    static final int MAX_PDF = 10 * 1024 * 1024;
    private final String key;

    Api(String key) {
        this.key = key;
    }

    JSONObject json(String path, JSONObject data) throws Exception {
        HttpURLConnection connection = connect(path, data);
        try {
            return new JSONObject(new String(read(connection.getInputStream(), 1024 * 1024), StandardCharsets.UTF_8));
        } finally {
            connection.disconnect();
        }
    }

    byte[] download(String path) throws Exception {
        HttpURLConnection connection = connect(path, null);
        try {
            return read(connection.getInputStream(), MAX_PDF);
        } finally {
            connection.disconnect();
        }
    }

    private HttpURLConnection connect(String path, JSONObject payload) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) URI.create(BuildConfig.SERVER + path).toURL().openConnection();
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(25_000);
        connection.setInstanceFollowRedirects(false);
        if (key != null) connection.setRequestProperty("Authorization", "Bearer " + key);
        try {
            if (payload != null) {
                byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = connection.getOutputStream()) {
                    out.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            if (status >= 200 && status < 300) return connection;
            InputStream stream = connection.getErrorStream();
            if (stream != null) {
                String raw = new String(read(stream, 32 * 1024), StandardCharsets.UTF_8);
                String detail = "";
                try {
                    detail = new JSONObject(raw).optString("error");
                } catch (org.json.JSONException ignored) {
                    // The reverse proxy may use its own error page.
                }
                if (!detail.isEmpty()) throw new ApiException(status, detail);
            }
            throw new ApiException(status, "Сервер вернул ошибку " + status + ".");
        } catch (Exception error) {
            connection.disconnect();
            throw error;
        }
    }

    static byte[] read(InputStream stream, int maxBytes) throws IOException {
        try (InputStream input = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int bytes;
            while ((bytes = input.read(buffer)) != -1) {
                if (out.size() + bytes > maxBytes) throw new ApiException("Файл превышает допустимый размер.");
                out.write(buffer, 0, bytes);
            }
            return out.toByteArray();
        }
    }

    static final class ApiException extends IOException {
        final int status;

        ApiException(String message) {
            this(0, message);
        }

        ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}
