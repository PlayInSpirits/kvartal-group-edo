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
    final String base;
    private final String key;

    Api(String base, String key) {
        if (key == null || !key.matches("[!-~]{32,256}")) {
            throw new IllegalArgumentException("Введите ключ доступа от администратора.");
        }
        URI url = parse(base);
        if (!"".equals(url.getRawPath()) && !"/".equals(url.getRawPath())) {
            throw new IllegalArgumentException("Укажите адрес сервера без пути.");
        }
        this.base = origin(url);
        this.key = key;
    }

    private Api(URI url) {
        this.base = origin(url);
        this.key = null;
    }

    private static URI parse(String value) {
        try {
            return URI.create(value.trim());
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("Проверьте адрес.");
        }
    }

    private static String origin(URI url) {
        boolean local = "http".equals(url.getScheme()) && "10.0.2.2".equals(url.getHost());
        if ((!local && !"https".equals(url.getScheme())) || url.getHost() == null
                || url.getUserInfo() != null || url.getRawQuery() != null || url.getRawFragment() != null
                || url.getPort() == 0 || url.getPort() > 65535) {
            throw new IllegalArgumentException("Проверьте HTTPS-адрес.");
        }
        return url.getScheme() + "://" + url.getRawAuthority();
    }

    static final class SigningLink {
        final Api api;
        final String path;

        SigningLink(String address) {
            URI url = parse(address);
            path = url.getRawPath();
            if (path == null || !path.matches("/s/[A-Za-z0-9_-]{32}")) {
                throw new IllegalArgumentException("Вставьте ссылку на документ из СМС.");
            }
            api = new Api(url);
        }

        JSONObject json(String action, JSONObject payload) throws Exception {
            return api.json(path + "/" + action, payload);
        }

        byte[] pdf() throws Exception {
            return api.download(path + "/pdf");
        }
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
        HttpURLConnection connection = (HttpURLConnection) URI.create(base + path).toURL().openConnection();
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
                if (!detail.isEmpty()) throw new ApiException(detail);
            }
            throw new ApiException("Сервер вернул ошибку " + status + ".");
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
        ApiException(String message) {
            super(message);
        }
    }
}
