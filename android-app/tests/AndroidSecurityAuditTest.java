import com.kashif.shield.updater.OtaUpdater;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Kashif Shield v2.9.0 — Android Security & Zero-Trust OTA Unit Verification Suite.
 * Runs directly on JVM in CI to prove:
 *  1. Empty/malformed SHA-256 updates are REJECTED (fail-closed)
 *  2. HTTP non-TLS updates are REJECTED
 *  3. Version downgrade updates are REJECTED
 *  4. Tampered APK files fail SHA-256 check and are immediately DELETED
 *  5. Genuine SHA-256 files pass cleanly
 *  6. Static security invariants: no hardcoded keystore passwords, Keystore token storage,
 *     unified authenticated API client in FamilyShieldController, no auto demo seeding on startup.
 */
public class AndroidSecurityAuditTest {

    private static int passed = 0;

    private static void assertThrowsSecurity(String name, Runnable fn) {
        try {
            fn.run();
            throw new AssertionError("FAIL [" + name + "]: expected SecurityException, but succeeded!");
        } catch (SecurityException expected) {
            passed++;
            System.out.println("  ✅ PASS: " + name);
        }
    }

    private static void assertTrue(String name, boolean cond) {
        if (!cond) throw new AssertionError("FAIL [" + name + "]");
        passed++;
        System.out.println("  ✅ PASS: " + name);
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Running Kashif Shield v2.9.0 Android Security Audit Tests...");

        // 1. Reject empty SHA-256
        OtaUpdater.UpdateInfo emptyHash = new OtaUpdater.UpdateInfo();
        emptyHash.latestVersion = "2.9.0";
        emptyHash.versionCode = OtaUpdater.CURRENT_VERSION_CODE + 1;
        emptyHash.downloadUrl = "https://kashif-shield-store.pages.dev/releases/kashif-shield-v2.9.0.apk";
        emptyHash.expectedSha256 = "";
        assertThrowsSecurity("OTA rejects empty SHA-256 checksum",
                () -> OtaUpdater.validateUpdateMetadata(emptyHash, OtaUpdater.CURRENT_VERSION_CODE));

        // 2. Reject HTTP update URL
        OtaUpdater.UpdateInfo httpUrl = new OtaUpdater.UpdateInfo();
        httpUrl.latestVersion = "2.9.0";
        httpUrl.versionCode = OtaUpdater.CURRENT_VERSION_CODE + 1;
        httpUrl.downloadUrl = "http://evil.example.com/fake.apk";
        httpUrl.expectedSha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        assertThrowsSecurity("OTA rejects insecure HTTP download URL",
                () -> OtaUpdater.validateUpdateMetadata(httpUrl, OtaUpdater.CURRENT_VERSION_CODE));

        // 3. Reject version downgrade
        OtaUpdater.UpdateInfo downgrade = new OtaUpdater.UpdateInfo();
        downgrade.latestVersion = "2.6.0";
        downgrade.versionCode = OtaUpdater.CURRENT_VERSION_CODE - 1;
        downgrade.downloadUrl = "https://kashif-shield-store.pages.dev/releases/old.apk";
        downgrade.expectedSha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        assertThrowsSecurity("OTA blocks version downgrade attack",
                () -> OtaUpdater.validateUpdateMetadata(downgrade, OtaUpdater.CURRENT_VERSION_CODE));

        // 4. Tampered file fails SHA-256 verification and is deleted!
        File tmpApk = File.createTempFile("kashif_ota_test_", ".apk");
        try (FileOutputStream fos = new FileOutputStream(tmpApk)) {
            fos.write("FAKE_TAMPERED_APK_PAYLOAD".getBytes(StandardCharsets.UTF_8));
        }
        String realHash = OtaUpdater.computeSha256Hex(tmpApk);
        // Valid hash passes
        OtaUpdater.verifyFileSha256OrDelete(tmpApk, realHash);
        assertTrue("OTA accepts file with valid matching SHA-256", tmpApk.exists());

        // Mismatched hash throws AND deletes file
        String wrongHash = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff";
        boolean deletedOnTamper = false;
        try {
            OtaUpdater.verifyFileSha256OrDelete(tmpApk, wrongHash);
        } catch (SecurityException e) {
            deletedOnTamper = !tmpApk.exists();
        }
        assertTrue("OTA rejects AND immediately deletes tampered APK on SHA-256 mismatch", deletedOnTamper);

        // 5. Static Security Invariants across repository files
        String buildScript = new String(Files.readAllBytes(Paths.get("build_apk.sh")), StandardCharsets.UTF_8);
        assertTrue("build_apk.sh has ZERO hardcoded 'kashif2026' password", !buildScript.contains("kashif2026"));

        String famCtrl = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/com/kashif/shield/telecom/FamilyShieldController.java")), StandardCharsets.UTF_8);
        assertTrue("FamilyShieldController uses unified CloudflareApiClient.fromPrefs(prefs)",
                famCtrl.contains("CloudflareApiClient.fromPrefs(prefs)")
                        && !famCtrl.contains("new CloudflareApiClient("));

        String famSvc = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/com/kashif/shield/telecom/FamilyGuardianForegroundService.java")), StandardCharsets.UTF_8);
        assertTrue("FamilyGuardianForegroundService uses unified CloudflareApiClient.fromPrefs(prefs)",
                famSvc.contains("CloudflareApiClient.fromPrefs(prefs)")
                        && !famSvc.contains("new CloudflareApiClient("));

        String mainAct = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/com/kashif/shield/ui/MainActivity.java")), StandardCharsets.UTF_8);
        assertTrue("MainActivity does NOT auto-seed demo notes on production startup",
                !mainAct.contains("seedInitialDemoNoteIfEmpty("));

        String manifest = new String(Files.readAllBytes(Paths.get(
                "app/src/main/AndroidManifest.xml")), StandardCharsets.UTF_8);
        assertTrue("AndroidManifest enforces allowBackup=false and usesCleartextTraffic=false",
                manifest.contains("android:allowBackup=\"false\"")
                        && manifest.contains("android:usesCleartextTraffic=\"false\""));

        String settings = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/com/kashif/shield/data/SettingsStore.java")), StandardCharsets.UTF_8);
        assertTrue("SettingsStore encrypts Device Token via Android Keystore SecureTokenStore",
                settings.contains("SecureTokenStore") && settings.contains("secureVault.getSecret(\"device_token\")"));

        String localDb = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/com/kashif/shield/data/KashifDbHelper.java")), StandardCharsets.UTF_8);
        assertTrue("Cloud directory pages are staged separately and swapped atomically after complete sync",
                localDb.contains("cloud_directory_staging")
                        && localDb.contains("commitCloudDirectorySnapshot()")
                        && localDb.contains("INSERT INTO cloud_directory_cache SELECT * FROM cloud_directory_staging")
                        && mainAct.contains("db.commitCloudDirectorySnapshot();"));

        String apiClient = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/com/kashif/shield/data/CloudflareApiClient.java")), StandardCharsets.UTF_8);
        assertTrue("CloudflareApiClient supports paged directory manifest and page requests",
                apiClient.contains("fetchDeltaSyncManifest()")
                        && apiClient.contains("fetchDeltaSyncPage(String snapshotId, int pageIndex)"));

        assertTrue("Android stores a completed snapshot checkpoint to avoid repeat mobile-data downloads",
                settings.contains("last_directory_snapshot_id")
                        && mainAct.contains("prefs.setLastDirectorySnapshotId(snapshotId);"));

        String gradle = new String(Files.readAllBytes(Paths.get("app/build.gradle")), StandardCharsets.UTF_8);
        String ota = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/com/kashif/shield/updater/OtaUpdater.java")), StandardCharsets.UTF_8);
        assertTrue("v2.9.0 release version is aligned across Gradle and OTA updater",
                gradle.contains("versionCode 8") && gradle.contains("versionName \"2.9.0\"")
                        && ota.contains("CURRENT_VERSION_CODE = 8")
                        && ota.contains("CURRENT_VERSION_NAME = \"2.9.0\""));

        System.out.println("==================================================");
        System.out.println("✅ ALL " + passed + " ANDROID SECURITY AUDIT TESTS PASSED!");
        System.out.println("==================================================");
    }
}
