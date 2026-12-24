package com.dshmobile.shell;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 快照版本戳（dsh-mobile 安卓移植）。
 *
 * 上游 getEngineReady() 只看 usr/bin/node 是否存在：覆盖安装新版 APK 后旧 usr 仍在，
 * 判定"已就绪"→ 新快照永不解压 → 升级静默不生效（开发机靠 run-as 删目录绕过，普通用户没有）。
 *
 * 本类以 APK 内 assets/snapshot.tar.xz 的 (CRC32, size) 为指纹：
 *  - 解压成功后把指纹写入 usr/.snapshot-stamp
 *  - 就绪判定要求 node 存在且指纹与当前 APK 一致
 *  - 指纹不一致（升级）时先清掉旧 usr 与临时 ._usr 再解压，避免新旧文件混杂
 */
public final class SnapshotStamp {

    static final String ENTRY = "assets/snapshot.tar.xz";
    static final String STAMP = ".snapshot-stamp";
    static final String TMP_DIR = "._usr";

    private SnapshotStamp() {}

    /** 当前 APK 内快照的指纹；读不到返回 null（调用方视为不匹配）。 */
    public static String current(Context ctx) {
        if (ctx == null) return null;
        ZipFile zip = null;
        try {
            String apk = ctx.getApplicationInfo().sourceDir;
            if (apk == null) return null;
            zip = new ZipFile(apk);
            ZipEntry e = zip.getEntry(ENTRY);
            if (e == null) return null;
            return e.getCrc() + ":" + e.getSize();
        } catch (Throwable t) {
            return null;
        } finally {
            if (zip != null) {
                try { zip.close(); } catch (IOException ignored) {}
            }
        }
    }

    static File stampFile(File usrDir) {
        return new File(usrDir, STAMP);
    }

    static String stored(File usrDir) {
        File f = stampFile(usrDir);
        if (!f.isFile() || f.length() > 128 || f.length() <= 0) return null;
        byte[] buf = new byte[(int) f.length()];
        FileInputStream in = null;
        int n;
        try {
            in = new FileInputStream(f);
            int off = 0;
            while (off < buf.length) {
                int r = in.read(buf, off, buf.length - off);
                if (r < 0) break;
                off += r;
            }
            n = off;
        } catch (IOException e) {
            return null;
        } finally {
            if (in != null) {
                try { in.close(); } catch (IOException ignored) {}
            }
        }
        return n > 0 ? new String(buf, 0, n) : null;
    }

    /** 解压成功后调用：记录当前快照指纹（先写临时文件再 rename，FBE 下 rename 合法）。 */
    public static void write(Context ctx, File usrDir) {
        String stamp = current(ctx);
        if (stamp == null || usrDir == null) return;
        File tmp = new File(usrDir, STAMP + ".tmp");
        File dst = stampFile(usrDir);
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tmp);
            out.write(stamp.getBytes("UTF-8"));
            out.flush();
            out.getFD().sync();
        } catch (Throwable t) {
            tmp.delete();
            return;
        } finally {
            if (out != null) {
                try { out.close(); } catch (IOException ignored) {}
            }
        }
        dst.delete();
        if (!tmp.renameTo(dst)) {
            tmp.delete();
        }
    }

    public static boolean matches(Context ctx, File usrDir) {
        if (usrDir == null) return false;
        String cur = current(ctx);
        String old = stored(usrDir);
        return cur != null && cur.equals(old);
    }

    /** 升级或残留时清理旧目录：usr 与解压临时目录 ._usr。任何失败都吞掉，由解压流程自然重试。 */
    public static void clean(File usrDir) {
        if (usrDir == null) return;
        File parent = usrDir.getParentFile();
        if (parent != null) {
            deleteQuietly(new File(parent, TMP_DIR));
        }
        if (usrDir.exists()) deleteQuietly(usrDir);
        usrDir.mkdirs();
    }

    static void deleteQuietly(File f) {
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) deleteQuietly(k);
        }
        f.delete();
    }
}
