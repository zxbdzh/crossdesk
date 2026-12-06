package cn.crossdesk.mobile;

import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

final class ForkUpdateManifest {
    static final String PLATFORM = "android-arm64";
    static final String PACKAGE_NAME = "cn.crossdesk.mobile";
    static final int MAX_MANIFEST_BYTES = 256 * 1024;
    static final int MAX_NOTES_CHARS = 2000;
    private static final long MAX_APK_BYTES = 512L * 1024 * 1024;

    interface SignatureVerifier {
        boolean verify(byte[] key, byte[] payload, byte[] signature);
    }

    record Release(String version, long versionCode, String tag, String filename, long size, String sha256,
                   String notes) {
        // 旧清单没有更新公告；保留六参数构造，测试与兼容调用按空公告处理。
        Release(String version, long versionCode, String tag, String filename, long size, String sha256) {
            this(version, versionCode, tag, filename, size, sha256, "");
        }

        String downloadUrl(String origin) { return origin + "/" + tag + "/" + filename; }
        boolean newerThan(long installedCode) { return versionCode > installedCode; }
    }

    static Release verify(byte[] json, byte[] key, List<String> origins, SignatureVerifier verifier)
            throws JSONException, CharacterCodingException {
        require(json.length > 0 && json.length <= MAX_MANIFEST_BYTES && key.length == 32);
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(json)).toString();
        JSONObject envelope = new JSONObject(text).getJSONObject("downloads")
                .getJSONObject(PLATFORM).getJSONObject("update");
        String payload = string(envelope, "payload");
        byte[] signature = hex(string(envelope, "signature"), 64);
        // 发布端签的是 payload 字符串的原始 UTF-8 字节，重排 JSON 字段会改变签名。
        require(verifier.verify(key, payload.getBytes(StandardCharsets.UTF_8), signature));
        JSONObject value = new JSONObject(payload);
        require(integer(value, "schema") == 1 && PLATFORM.equals(string(value, "platform"))
                && PACKAGE_NAME.equals(string(value, "packageName")));
        String version = string(value, "version");
        require(version.length() < 64 && version.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9]+)?"));
        long code = integer(value, "versionCode");
        long size = integer(value, "size");
        require(code > 0 && code <= 2_100_000_000L && size > 0 && size <= MAX_APK_BYTES);
        // APK 显示短版本，发布文件和 tag 则带同一个日期，方便定位具体构建。
        String filename = string(value, "filename");
        String prefix = "crossdesk-android-arm64-v";
        require(filename.matches(prefix + java.util.regex.Pattern.quote(version) + "-[0-9]{8}\\.apk"));
        String tag = "android-v" + filename.substring(prefix.length(), filename.length() - 4);
        String sha256 = string(value, "sha256").toLowerCase(java.util.Locale.ROOT);
        hex(sha256, 32);
        Release release = new Release(version, code, tag, filename, size, sha256, notes(value));
        String url = string(value, "url");
        // 完整匹配可信源 + tag + 文件名，避免前缀碰撞、路径穿越及额外的查询参数。
        require(origins.stream().anyMatch(origin -> release.downloadUrl(origin).equals(url)));
        return release;
    }

    static List<String> urls(String csv, boolean downloadOrigins) {
        List<String> result = new ArrayList<>();
        for (String part : csv.split(",")) {
            String url = part.trim();
            if (downloadOrigins) url = url.replaceFirst("/+$", "");
            URI uri = httpsUri(url);
            if (uri != null && (!downloadOrigins || (uri.getRawQuery() == null
                    && uri.getRawPath().endsWith("/releases/download"))) && !result.contains(url)) {
                result.add(url);
            }
        }
        return result;
    }

    static URI httpsUri(String url) {
        try {
            URI uri = URI.create(url);
            return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null
                    && uri.getRawFragment() == null ? uri : null;
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    static byte[] hex(String text, int length) throws JSONException {
        require(text.length() == length * 2 && text.matches("[0-9a-fA-F]+"));
        byte[] result = new byte[length];
        for (int i = 0; i < length; i++) {
            result[i] = (byte)((Character.digit(text.charAt(i * 2), 16) << 4)
                    | Character.digit(text.charAt(i * 2 + 1), 16));
        }
        return result;
    }

    private static String string(JSONObject json, String name) throws JSONException {
        Object value = json.get(name);
        if (value instanceof String text) return text;
        throw new JSONException("Expected string: " + name);
    }

    private static String notes(JSONObject json) throws JSONException {
        Object value = json.opt("notes");
        if (value == null) return "";
        if (!(value instanceof String text)) throw new JSONException("Expected string: notes");
        // 公告只用于展示；异常超长的清单不该撑大弹窗，截断到统一上限。
        return text.length() > MAX_NOTES_CHARS
                ? text.substring(0, MAX_NOTES_CHARS - 1) + "…" : text;
    }

    private static long integer(JSONObject json, String name) throws JSONException {
        Object value = json.get(name);
        if (value instanceof Integer || value instanceof Long) return ((Number)value).longValue();
        throw new JSONException("Expected integer: " + name);
    }

    private static void require(boolean condition) throws JSONException {
        if (!condition) throw new JSONException("Invalid Android update manifest");
    }
}
