package cn.crossdesk.mobile;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.core.content.pm.PackageInfoCompat;

import org.json.JSONException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

import javax.net.ssl.HttpsURLConnection;

/** 自用更新独立于官方版本查询；状态只在主线程读写。 */
final class ForkUpdateClient {
    enum Status { IDLE, CHECKING, AVAILABLE, UP_TO_DATE, CHECK_FAILED, DOWNLOADING, DOWNLOAD_FAILED, READY }

    private static final int CONNECT_TIMEOUT = 5000;
    private static final int MANIFEST_TIMEOUT = 10000;
    private static final int APK_TIMEOUT = 30000;
    private static final long MAX_APK_DURATION = 30 * 60 * 1000L;
    static final String CACHE_FOLDER = "app-updates";
    private static final ExecutorService DISCONNECT = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "CrossDesk update disconnect");
        thread.setDaemon(true);
        return thread;
    });

    private final Context context;
    private final byte[] publicKey;
    private final List<String> manifests;
    private final List<String> origins;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable changed;
    private final long currentVersionCode;
    final String releasesUrl;
    final boolean configured;
    private Work active;
    private boolean enabled;
    private ForkUpdateManifest.Release release;

    Status status = Status.IDLE;
    int progress;
    private File apk;

    ForkUpdateClient(Context context, Runnable changed) {
        this.context = context.getApplicationContext();
        this.changed = changed;
        currentVersionCode = installedVersionCode(this.context);
        byte[] key;
        try { key = ForkUpdateManifest.hex(BuildConfig.FORK_UPDATE_PUBLIC_KEY, 32); }
        catch (JSONException error) { key = new byte[0]; }
        publicKey = key;
        manifests = ForkUpdateManifest.urls(BuildConfig.FORK_UPDATE_MANIFEST_URLS, false);
        origins = ForkUpdateManifest.urls(BuildConfig.FORK_UPDATE_DOWNLOAD_ORIGINS, true);
        configured = publicKey.length == 32 && !manifests.isEmpty() && !origins.isEmpty();
        releasesUrl = ForkUpdateManifest.httpsUri(BuildConfig.FORK_RELEASES_URL) == null
                ? "" : BuildConfig.FORK_RELEASES_URL;
    }

    private static long installedVersionCode(Context context) {
        try {
            // 与设备上实际安装的版本比较，避免显示版本或构建参数影响升级判断。
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return PackageInfoCompat.getLongVersionCode(info);
        } catch (PackageManager.NameNotFoundException error) {
            return -1;
        }
    }

    String availableVersion() { return release == null ? "" : release.version(); }
    String availableNotes() { return release == null ? "" : release.notes(); }
    boolean ready() { return status == Status.READY && release != null; }
    boolean downloadFailed() { return status == Status.DOWNLOAD_FAILED; }

    void setEnabled(boolean value) {
        if (enabled == value) return;
        enabled = value;
        if (!enabled && active != null) cancelWork();
        else if (enabled && status != Status.READY) checkNow();
        else changed.run();
    }

    void checkNow() {
        if (!enabled || active != null) return;
        start(Status.CHECKING, work -> {
            ForkUpdateManifest.Release result = checkMirrors(work);
            finish(work, () -> {
                if (result == null) { status = Status.CHECK_FAILED; return; }
                ForkUpdateManifest.Release latest = result.newerThan(currentVersionCode) ? result : null;
                // 只按 APK 摘要判断构建是否变化；公告更新不应丢弃已下载好的安装包。
                if (release == null || !release.sha256().equals(result.sha256())) apk = null;
                release = latest;
                status = idleStatus(Status.UP_TO_DATE);
            });
        });
    }

    private ForkUpdateManifest.Release checkMirrors(Work work) {
        if (currentVersionCode <= 0 || !configured) return null;
        ForkUpdateManifest.Release lastValid = null;
        for (String address : manifests) {
            if (work.cancelled) return null;
            try {
                byte[] body = work.get(address, MANIFEST_TIMEOUT, connection -> {
                    if (connection.getContentLengthLong() > ForkUpdateManifest.MAX_MANIFEST_BYTES)
                        throw new IOException("Manifest too large");
                    ByteArrayOutputStream output = new ByteArrayOutputStream();
                    long deadline = SystemClock.elapsedRealtime() + MANIFEST_TIMEOUT;
                    try (InputStream input = connection.getInputStream()) {
                        readBounded(work, input, ForkUpdateManifest.MAX_MANIFEST_BYTES, deadline,
                                (buffer, count, total) -> output.write(buffer, 0, count));
                    }
                    return output.toByteArray();
                });
                lastValid = ForkUpdateManifest.verify(body, publicKey, origins, NativeSession::nVerifyUpdateSignature);
                if (lastValid.newerThan(currentVersionCode)) return lastValid;
            } catch (Exception | UnsatisfiedLinkError ignored) {
                // 清单损坏或验签失败时仍可尝试后续镜像，不退回无签名的官方检查。
            }
        }
        return lastValid;
    }

    void download() {
        if (!enabled || active != null || release == null || status == Status.READY) return;
        ForkUpdateManifest.Release selected = release;
        start(Status.DOWNLOADING, work -> {
            File result = downloadMirrors(work, selected);
            finish(work, () -> {
                apk = result;
                status = result == null ? Status.DOWNLOAD_FAILED : Status.READY;
            });
        });
    }

    private File downloadMirrors(Work work, ForkUpdateManifest.Release selected) {
        try {
            File folder = new File(context.getCacheDir(), CACHE_FOLDER);
            if (!folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory()) return null;
            // 相同版本可能重新打包，按摘要区分缓存，避免覆盖已交给安装器的文件。
            File target = new File(folder, selected.sha256() + ".apk");
            if (target.isFile()) {
                try { verifyApk(context, target, selected); return target; }
                catch (Exception ignored) { /* 缓存损坏时重新下载。 */ }
            }
            // 让包管理器按 APK 解析；临时文件留在 FileProvider 共享目录之外。
            File part = File.createTempFile("apk-", ".apk", context.getCacheDir());
            long deadline = SystemClock.elapsedRealtime() + MAX_APK_DURATION;
            try {
                for (String origin : origins) {
                    if (work.cancelled || SystemClock.elapsedRealtime() >= deadline) return null;
                    work.lastProgress = -1;
                    postProgress(work, 0);
                    try {
                        work.get(selected.downloadUrl(origin), APK_TIMEOUT, connection -> {
                            long length = connection.getContentLengthLong();
                            if (length >= 0 && length != selected.size()) throw new IOException("APK size mismatch");
                            try (InputStream input = connection.getInputStream(); FileOutputStream output = new FileOutputStream(part)) {
                                readBounded(work, input, selected.size(), deadline, (buffer, count, total) -> {
                                    output.write(buffer, 0, count);
                                    postProgress(work, (int)(total * 100 / selected.size()));
                                });
                            }
                            return null;
                        });
                        verifyApk(context, part, selected);
                        if (work.cancelled) return null;
                        Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                        pruneOldPackages(folder, target);
                        return target;
                    } catch (Exception ignored) {
                        // HTTP、大小、哈希或包信息校验失败都从下一镜像重新下载。
                    }
                }
            } finally {
                part.delete();
            }
        } catch (IOException ignored) {
            // 缓存空间不足等本地错误交给界面提示和重试。
        }
        return null;
    }

    private static void pruneOldPackages(File folder, File retained) {
        File[] files = folder.listFiles();
        if (files == null) return;
        long expired = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000;
        for (File file : files) {
            if (!file.equals(retained) && file.lastModified() < expired) file.delete();
        }
    }

    static void verifyApk(Context context, File file, ForkUpdateManifest.Release selected) throws Exception {
        if (!file.isFile() || file.length() != selected.size() || !selected.sha256().equals(sha256(file)))
            throw new IOException("APK size or hash mismatch");
        PackageInfo info = context.getPackageManager().getPackageArchiveInfo(file.getAbsolutePath(), 0);
        if (info == null || !ForkUpdateManifest.PACKAGE_NAME.equals(info.packageName)
                || !selected.version().equals(info.versionName)
                || PackageInfoCompat.getLongVersionCode(info) != selected.versionCode())
            throw new IOException("APK identity/version mismatch");
    }

    static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            for (int count; (count = input.read(buffer)) != -1;) digest.update(buffer, 0, count);
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte value : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return hex.toString();
    }

    void cancelDownload() {
        if (status == Status.DOWNLOADING) cancelWork();
    }

    File installableApk() {
        if (!enabled || active != null || status != Status.READY || release == null) return null;
        if (apk == null || !apk.isFile() || apk.length() != release.size()) {
            apk = null;
            status = Status.DOWNLOAD_FAILED;
            changed.run();
            return null;
        }
        return apk;
    }

    private Status idleStatus(Status noRelease) {
        if (release == null) return noRelease;
        return apk == null ? Status.AVAILABLE : Status.READY;
    }

    private void start(Status started, Consumer<Work> action) {
        Work work = new Work();
        active = work;
        status = started;
        progress = 0;
        changed.run();
        Thread thread = new Thread(() -> action.accept(work), "CrossDesk " + started);
        thread.setDaemon(true);
        thread.start();
    }

    private void finish(Work work, Runnable result) {
        main.post(() -> {
            if (active != work) return;
            active = null;
            result.run();
            changed.run();
        });
    }

    private void postProgress(Work work, int value) {
        if (work.lastProgress == value) return;
        work.lastProgress = value;
        main.post(() -> {
            if (active != work) return;
            progress = value;
            changed.run();
        });
    }

    private void cancelWork() {
        Work work = active;
        active = null;
        work.cancelled = true;
        // 断开 HTTPS 流可能阻塞，连接或离开页面时不能在 UI 线程等待。
        HttpsURLConnection connection = work.connection;
        if (connection != null) DISCONNECT.execute(connection::disconnect);
        status = idleStatus(Status.IDLE);
        changed.run();
    }

    private interface Sink { void write(byte[] buffer, int count, long total) throws IOException; }

    private static void readBounded(Work work, InputStream input, long limit, long deadline, Sink sink)
            throws IOException {
        byte[] buffer = new byte[65536];
        long total = 0;
        while (!work.cancelled && SystemClock.elapsedRealtime() < deadline) {
            int count = input.read(buffer);
            if (count == -1) return;
            total += count;
            if (total > limit) throw new IOException("Update response too large");
            sink.write(buffer, count, total);
        }
        throw new IOException("Update request cancelled or timed out");
    }

    private interface Body<T> { T read(HttpsURLConnection connection) throws IOException; }

    private static final class Work {
        volatile boolean cancelled;
        volatile HttpsURLConnection connection;
        int lastProgress = -1;

        <T> T get(String address, int readTimeout, Body<T> body) throws IOException {
            URI uri = ForkUpdateManifest.httpsUri(address);
            URI start = uri;
            // GitHub Releases 会跳转到版本化链接，再跳到附件 CDN。每一跳都单独验证。
            for (int redirects = 0; uri != null && !cancelled && redirects <= 5; redirects++) {
                HttpsURLConnection opened = (HttpsURLConnection)uri.toURL().openConnection();
                try {
                    connection = opened;
                    if (cancelled) break;
                    opened.setConnectTimeout(CONNECT_TIMEOUT);
                    opened.setReadTimeout(readTimeout);
                    opened.setUseCaches(false);
                    opened.setInstanceFollowRedirects(false);
                    opened.setRequestProperty("Accept-Encoding", "identity");
                    int code = opened.getResponseCode();
                    if (code == 200) return body.read(opened);
                    if (code != 301 && code != 302 && code != 303 && code != 307 && code != 308) break;
                    uri = redirect(start, uri, opened.getHeaderField("Location"));
                } finally {
                    opened.disconnect();
                    connection = null;
                }
            }
            throw new IOException("Update request failed");
        }
    }

    static URI redirect(URI start, URI current, String location) {
        if (location == null) return null;
        URI target;
        try { target = ForkUpdateManifest.httpsUri(current.resolve(location).toString()); }
        catch (IllegalArgumentException error) { return null; }
        if (target == null) return null;
        if (start.getHost().equalsIgnoreCase(target.getHost()) && start.getPort() == target.getPort()) return target;
        if (target.getPort() != -1 && target.getPort() != 443) return null;
        String host = target.getHost().toLowerCase(Locale.ROOT);
        if (host.equals("github.com") || host.equals("release-assets.githubusercontent.com")
                || host.equals("objects.githubusercontent.com")) return target;
        return null;
    }
}
