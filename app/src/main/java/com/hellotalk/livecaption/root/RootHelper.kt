package com.hellotalk.livecaption.root

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

object RootHelper {
    private const val TAG = "RootHelper"

    /**
     * Check if su binary exists in standard system paths
     */
    fun isRootAvailable(): Boolean {
        val paths = arrayOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/system/sd/xbin/su",
            "/system/bin/failsafe/su",
            "/data/local/xbin/su",
            "/data/local/bin/su",
            "/data/local/su"
        )
        for (path in paths) {
            if (File(path).exists()) return true
        }
        return false
    }

    /**
     * Test executing su to confirm root permission is actually granted by Magisk/SuperSU
     */
    suspend fun checkSuGranted(): Boolean = withContext(Dispatchers.IO) {
        return@withContext try {
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val line = reader.readLine()
            process.waitFor()
            line != null && line.contains("uid=0")
        } catch (e: Exception) {
            Log.e(TAG, "Error executing su: ${e.message}")
            false
        }
    }

    /**
     * Run a shell command with root (su)
     */
    suspend fun executeCommand(cmd: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        return@withContext try {
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val output = StringBuilder()
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                output.append(line).append("\n")
            }
            val exitCode = process.waitFor()
            Pair(exitCode == 0, output.toString().trim())
        } catch (e: Exception) {
            Log.e(TAG, "Failed to exec root cmd '$cmd': ${e.message}")
            Pair(false, e.message ?: "Unknown error")
        }
    }

    /**
     * Grant CAPTURE_AUDIO_OUTPUT permission using root shell
     */
    suspend fun grantCaptureAudioPermission(packageName: String): Boolean {
        val cmd = "pm grant $packageName android.permission.CAPTURE_AUDIO_OUTPUT"
        val (success, _) = executeCommand(cmd)
        return success
    }

    /**
     * Automatically create a systemless Magisk module or copy APK to /system/priv-app
     * so android.permission.CAPTURE_AUDIO_OUTPUT can be permanently retained.
     */
    suspend fun installAsSystemPrivApp(context: Context): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val apkSource = context.packageCodePath
        val pkgName = context.packageName
        val moduleDir = "/data/adb/modules/ht_live_caption"
        val privAppDir = "$moduleDir/system/priv-app/HelloTalkLiveCaption"

        // Magisk systemless module approach (safest on Android 8.1/9 MIUI):
        val script = """
            mkdir -p "$privAppDir"
            cp -f "$apkSource" "$privAppDir/HelloTalkLiveCaption.apk"
            chmod 644 "$privAppDir/HelloTalkLiveCaption.apk"
            echo "id=ht_live_caption" > "$moduleDir/module.prop"
            echo "name=HelloTalk Live Caption Priv-App" >> "$moduleDir/module.prop"
            echo "version=v1.0" >> "$moduleDir/module.prop"
            echo "versionCode=1" >> "$moduleDir/module.prop"
            echo "author=Antigravity" >> "$moduleDir/module.prop"
            echo "description=Mounts HelloTalk Live Caption as Priv-App for Bluetooth Remote Submix capture" >> "$moduleDir/module.prop"
            touch "$moduleDir/auto_mount"
        """.trimIndent()

        val (success, out) = executeCommand(script)
        if (success) {
            Pair(true, "Magisk Priv-App module created! Reboot your phone to activate.")
        } else {
            // Fallback: try remount /system directly if system is writable
            val directRemount = """
                mount -o rw,remount /system
                mkdir -p /system/priv-app/HelloTalkLiveCaption
                cp -f "$apkSource" /system/priv-app/HelloTalkLiveCaption/HelloTalkLiveCaption.apk
                chmod 644 /system/priv-app/HelloTalkLiveCaption/HelloTalkLiveCaption.apk
                mount -o ro,remount /system
            """.trimIndent()
            val (directSuccess, directOut) = executeCommand(directRemount)
            if (directSuccess) {
                Pair(true, "Copied directly to /system/priv-app! Reboot device to apply.")
            } else {
                Pair(false, "Failed to install priv-app: $out | $directOut")
            }
        }
    }
}
