package moe.ono.core;

import static moe.ono.util.io.FileUtils.copyFile;

import android.content.Context;

import androidx.annotation.NonNull;

import com.tencent.mmkv.MMKV;

import java.io.File;
import java.io.IOException;

import moe.ono.util.FileUtils;
import moe.ono.util.HostInfo;
import moe.ono.util.Logger;


public class NativeCoreBridge {
    static {
        System.loadLibrary("dexkit");
    }


    private NativeCoreBridge() {
        throw new AssertionError("No instances for you!");
    }


    private static boolean sPrimaryNativeLibraryInitialized = false;

    public static void initNativeCore() {
        Context context = HostInfo.getApplication();

        // init mmkv
        initializeMmkvForPrimaryNativeLibrary(context);

        // no native code yet ...
    }

    /**
     * Load native library and initialize MMKV
     *
     * @param ctx Application context
     * @throws LinkageError if failed to load native library
     */
    public static synchronized void initializeMmkvForPrimaryNativeLibrary(@NonNull Context ctx) {
        if (sPrimaryNativeLibraryInitialized) {
            return;
        }

        // Never place durable module settings on shared/external media storage.
        // Android may expose a different external-media mount after QQ is restarted,
        // which makes MMKV appear empty even though the previous database still exists.
        // Internal app filesDir is stable for the lifetime of the QQ installation.
        File mmkvDir = new File(ctx.getFilesDir(), "tnt_mmkv");
        if (!mmkvDir.exists() && !mmkvDir.mkdirs() && !mmkvDir.isDirectory()) {
            throw new IllegalStateException("Cannot create private TNT MMKV directory: " + mmkvDir);
        }

        // Migrate databases written by previous TNT/Ono versions. Copy, do not move:
        // if migration is interrupted, the old database remains available for retry.
        // Prefer the previous active external location before the older internal fallback.
        File[] externalMediaDirs = ctx.getExternalMediaDirs();
        if (externalMediaDirs != null) {
            for (File externalMediaDir : externalMediaDirs) {
                if (externalMediaDir == null) continue;
                File legacyExternalDir = new File(externalMediaDir, "ono_mmkv");
                migrateLegacyMmkvDirectory(legacyExternalDir, mmkvDir);
            }
        }
        File legacyInternalDir = new File(ctx.getFilesDir(), "ono_mmkv");
        migrateLegacyMmkvDirectory(legacyInternalDir, mmkvDir);

        // MMKV requires a ".tmp" cache directory.
        File cacheDir = new File(mmkvDir, ".tmp");
        if (!cacheDir.exists() && !cacheDir.mkdirs() && !cacheDir.isDirectory()) {
            throw new IllegalStateException("Cannot create TNT MMKV cache directory: " + cacheDir);
        }

        MMKV.initialize(ctx, mmkvDir.getAbsolutePath());
        MMKV globalConfig = MMKV.mmkvWithID("global_config", MMKV.MULTI_PROCESS_MODE);
        MMKV globalCache = MMKV.mmkvWithID("global_cache", MMKV.MULTI_PROCESS_MODE);
        if (globalConfig == null || globalCache == null) {
            throw new IllegalStateException("Failed to open TNT MMKV stores at " + mmkvDir);
        }
        Logger.i("TNT MMKV ready: " + mmkvDir.getAbsolutePath()
                + ", configKeys=" + globalConfig.count()
                + ", cacheKeys=" + globalCache.count());
        sPrimaryNativeLibraryInitialized = true;
    }

    /**
     * Copy legacy MMKV database files into the stable private directory.
     * Existing destination files always win, and legacy sources are never deleted.
     */
    private static void migrateLegacyMmkvDirectory(@NonNull File sourceDir, @NonNull File targetDir) {
        if (!sourceDir.isDirectory() || sourceDir.getAbsolutePath().equals(targetDir.getAbsolutePath())) {
            return;
        }
        File[] files = sourceDir.listFiles();
        if (files == null) {
            Logger.w("Cannot list legacy TNT MMKV directory: " + sourceDir);
            return;
        }
        for (File source : files) {
            if (!source.isFile() || ".tmp".equals(source.getName())) continue;
            File target = new File(targetDir, source.getName());
            if (target.exists() && (target.length() > 0 || source.length() == 0)) continue;
            try {
                copyFile(source, target);
                Logger.i("Migrated legacy TNT MMKV file: " + source.getName()
                        + " from " + sourceDir.getAbsolutePath());
            } catch (IOException error) {
                Logger.e("Failed to migrate legacy TNT MMKV file: " + source, error);
            }
        }
    }

}
