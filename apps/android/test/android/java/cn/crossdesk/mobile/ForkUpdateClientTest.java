package cn.crossdesk.mobile;

import android.content.Context;
import android.content.pm.PackageInfo;

import androidx.core.content.pm.PackageInfoCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ForkUpdateClientTest {
    private static final String ORIGIN = "https://github.com/owner/project/releases/download";
    private static final String MIRROR = "https://proxy.example/" + ORIGIN;
    private static final String TAG = "android-v1.7.9-2-20261201";
    private static final String FILENAME = "crossdesk-android-arm64-v1.7.9-2-20261201.apk";
    private static final String HASH = repeatedHex("ab", 32);
    private static final String SIGNATURE = repeatedHex("01", 64);

    @Test public void nativeEd25519ChecksPayloadAndKey() throws Exception {
        // RFC 8032 的单字节测试向量；使用实际 JNI，覆盖 Android 侧的参数传递。
        byte[] key = ForkUpdateManifest.hex("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c", 32);
        byte[] signature = ForkUpdateManifest.hex(
                "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da"
                + "085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00", 64);
        byte[] payload = {0x72};
        assertTrue(NativeSession.nVerifyUpdateSignature(key, payload, signature));
        assertFalse(NativeSession.nVerifyUpdateSignature(key, new byte[]{0x73}, signature));
        assertFalse(NativeSession.nVerifyUpdateSignature(new byte[32], payload, signature));
        assertFalse(NativeSession.nVerifyUpdateSignature(key, payload, new byte[63]));
    }

    @Test public void manifestVerifiesOriginalBytesAndComparesVersionCodes() throws Exception {
        String payload = payload().toString(2) + "\n";
        var release = ForkUpdateManifest.verify(envelope(payload), new byte[32], Arrays.asList(MIRROR, ORIGIN),
                (key, bytes, signature) -> {
                    assertArrayEquals(utf8(payload), bytes);
                    assertEquals(64, signature.length);
                    assertEquals(1, signature[0]);
                    return true;
                });
        assertEquals("1.7.9-2", release.version());
        assertEquals(TAG, release.tag());
        assertEquals(HASH, release.sha256());
        assertEquals("", release.notes());
        assertEquals(MIRROR + "/" + TAG + "/" + FILENAME, release.downloadUrl(MIRROR));
        assertTrue(release.newerThan(41));
        assertFalse(release.newerThan(42));
        assertFalse(release.newerThan(43));
        assertThrows(JSONException.class, () -> ForkUpdateManifest.verify(envelope(payload), new byte[32],
                Collections.singletonList(ORIGIN), (key, bytes, signature) -> false));
    }

    @Test public void signedButInvalidFieldsAreRejected() throws Exception {
        assertRejected(payload().put("platform", "windows-x64"));
        assertRejected(payload().put("packageName", "example.other"));
        assertRejected(payload().put("versionCode", "42"));
        assertRejected(payload().put("versionCode", 0));
        assertRejected(payload().put("size", 512L * 1024 * 1024 + 1));
        assertRejected(payload().put("sha256", "ab"));
        assertRejected(payload().put("filename", "crossdesk-android-arm64-v1.7.9-20261201.apk"));
        assertRejected(payload().put("url", ORIGIN + "/invalid/" + FILENAME));
        assertRejected(payload().put("url", ORIGIN + "/" + TAG + "/" + FILENAME + "?x=1"));
    }

    @Test public void manifestParsesOptionalReleaseNotesAndBoundsThem() throws Exception {
        String notes = "更新内容\n- 默认展开侧栏\n- 新增更新弹窗";
        var release = ForkUpdateManifest.verify(envelope(payload().put("notes", notes).toString()),
                new byte[32], Collections.singletonList(ORIGIN), (key, bytes, signature) -> true);
        assertEquals(notes, release.notes());

        String longNotes = String.join("", Collections.nCopies(2500, "a"));
        release = ForkUpdateManifest.verify(envelope(payload().put("notes", longNotes).toString()),
                new byte[32], Collections.singletonList(ORIGIN), (key, bytes, signature) -> true);
        assertEquals(ForkUpdateManifest.MAX_NOTES_CHARS, release.notes().length());
        assertTrue(release.notes().endsWith("…"));

        assertRejected(payload().put("notes", 42));
    }

    @Test public void redirectsAllowConfiguredSourceAndGithubReleaseHosts() {
        URI source = URI.create(MIRROR + "/" + TAG + "/" + FILENAME);
        assertEquals(URI.create("https://proxy.example/asset.apk"),
                ForkUpdateClient.redirect(source, source, "/asset.apk"));
        URI github = ForkUpdateClient.redirect(source, source, ORIGIN + "/" + TAG + "/" + FILENAME);
        assertNotNull(github);
        URI attachment = URI.create("https://release-assets.githubusercontent.com/asset?download=1");
        assertEquals(attachment, ForkUpdateClient.redirect(source, github, attachment.toString()));
        assertNull(ForkUpdateClient.redirect(source, github, "http://github.com/asset"));
        assertNull(ForkUpdateClient.redirect(source, github, "https://github.com.example/asset"));
        assertNull(ForkUpdateClient.redirect(source, github, "https://someone@github.com/asset"));
        assertNull(ForkUpdateClient.redirect(source, github, "https://github.com:444/asset"));
        assertEquals(Arrays.asList(MIRROR, ORIGIN), ForkUpdateManifest.urls(
                MIRROR + "/," + ORIGIN + "," + ORIGIN + ",http://github.com/releases/download", true));
    }

    @Test public void downloadedApkMustMatchSignedSizeHashAndAndroidVersion() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Context context = instrumentation.getTargetContext();
        File apk = new File(context.getApplicationInfo().sourceDir);
        PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
        long code = PackageInfoCompat.getLongVersionCode(info);
        long size = apk.length();
        String hash = ForkUpdateClient.sha256(apk);
        ForkUpdateClient.verifyApk(context, apk, release(info.versionName, code, size, hash));
        assertThrows(IOException.class, () -> ForkUpdateClient.verifyApk(context, apk,
                release(info.versionName, code, size + 1, hash)));
        assertThrows(IOException.class, () -> ForkUpdateClient.verifyApk(context, apk,
                release(info.versionName, code, size, repeatedHex("00", 32))));
        assertThrows(IOException.class, () -> ForkUpdateClient.verifyApk(context, apk,
                release(info.versionName, code + 1, size, hash)));
        assertThrows(IOException.class, () -> ForkUpdateClient.verifyApk(context, apk,
                release("0.0.0-invalid", code, size, hash)));
        File otherApk = new File(instrumentation.getContext().getApplicationInfo().sourceDir);
        PackageInfo otherInfo = context.getPackageManager().getPackageArchiveInfo(otherApk.getAbsolutePath(), 0);
        assertNotNull(otherInfo);
        assertThrows(IOException.class, () -> ForkUpdateClient.verifyApk(context, otherApk,
                release(otherInfo.versionName, PackageInfoCompat.getLongVersionCode(otherInfo),
                        otherApk.length(), ForkUpdateClient.sha256(otherApk))));
    }

    private static ForkUpdateManifest.Release release(String version, long code, long size, String hash) {
        return new ForkUpdateManifest.Release(version, code, TAG, FILENAME, size, hash);
    }

    private static void assertRejected(JSONObject fields) {
        assertThrows(JSONException.class, () -> ForkUpdateManifest.verify(envelope(fields.toString()),
                new byte[32], Collections.singletonList(ORIGIN), (key, bytes, signature) -> true));
    }

    private static JSONObject payload() throws JSONException {
        return new JSONObject().put("schema", 1).put("platform", "android-arm64")
                .put("version", "1.7.9-2").put("versionCode", 42).put("packageName", "cn.crossdesk.mobile")
                .put("filename", FILENAME).put("size", 1024).put("sha256", repeatedHex("AB", 32))
                .put("url", ORIGIN + "/" + TAG + "/" + FILENAME);
    }

    private static byte[] envelope(String payload) throws JSONException {
        JSONObject update = new JSONObject().put("payload", payload).put("signature", SIGNATURE);
        JSONObject downloads = new JSONObject().put("android-arm64", new JSONObject().put("update", update));
        return utf8(new JSONObject().put("downloads", downloads).toString());
    }

    private static String repeatedHex(String pair, int count) {
        return String.join("", Collections.nCopies(count, pair));
    }

    private static byte[] utf8(String value) { return value.getBytes(StandardCharsets.UTF_8); }
}
