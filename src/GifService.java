package com.kiraieee.gifsave;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** Does the actual work: resolve -> download -> convert -> save -> notify. */
public class GifService extends Service {

    private static final String CH_WORK = "gifshare_progress";
    private static final String CH_RESULT = "gifshare_done";
    private static final int ID_WORK = 1;
    private static final int ID_RESULT = 2;

    private final ArrayDeque<Intent> queue = new ArrayDeque<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean running;
    private volatile long lastNotify;
    private volatile int lastPct = -2;

    public static void start(Context ctx, String link, Options o) {
        Intent i = new Intent(ctx, GifService.class);
        i.putExtra("link", link);
        i.putExtra("opts", o.encode());
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            synchronized (queue) {
                queue.add(intent);
            }
        }
        ensureChannels();
        startForeground(ID_WORK, workNotif("Starting…", -1));
        if (!running) {
            running = true;
            new Thread(this::worker, "gifshare").start();
        }
        return START_NOT_STICKY;
    }

    private void worker() {
        while (true) {
            Intent i;
            synchronized (queue) {
                i = queue.poll();
            }
            if (i == null) break;
            runJob(i);
        }
        running = false;
        stopForeground(true);
        stopSelf();
    }

    private void runJob(Intent i) {
        File src = null, tmp = null;
        try {
            String link = i.getStringExtra("link");
            Options o = Options.decode(i.getStringExtra("opts"));
            if (link == null || link.isEmpty()) throw new IOException("no link");

            notifyWork("Resolving link…", -1);
            MediaInfo mi = LinkResolver.resolve(link);
            if (mi == null) throw new IOException("no media in that post");

            src = new File(getCacheDir(), "src_" + System.currentTimeMillis());
            final long[] lastT = {0};
            Net.download(mi.url, src, (done, total) -> {
                long now = System.currentTimeMillis();
                if (now - lastT[0] < 300) return;
                lastT[0] = now;
                int pct = total > 0 ? (int) (100 * done / total) : -1;
                notifyWork(pct >= 0 ? "Downloading… " + pct + "%" : "Downloading…", pct);
            });

            android.util.Log.w("gifshare", "resolved " + mi + " file=" + src.length());
            if (o.video) {
                String ext = extOf(mi.url);
                notifyWork("Saving…", -1);
                notifyDone(saveToDownloads(src, ext, mimeOf(ext)));
                return;
            }
            tmp = new File(getCacheDir(), "out_" + System.currentTimeMillis() + ".gif");
            GifConvert.Result r = GifConvert.convert(src, tmp, o, this::onPhase);

            Saved s = saveToDownloads(tmp, "gif", "image/gif");
            s.width = r.width; s.height = r.height; s.frames = r.frames;
            s.durationMs = r.durationMs; s.attempts = r.attempts;
            notifyDone(s);
        } catch (Throwable t) {
            notifyFail(t);
        } finally {
            if (src != null) src.delete();
            if (tmp != null) tmp.delete();
        }
    }

    private void onPhase(String phase, int percent) {
        long now = System.currentTimeMillis();
        if (percent == lastPct && now - lastNotify < 800) return;
        if (now - lastNotify < 250 && percent >= 0) return;
        lastNotify = now;
        lastPct = percent;
        notifyWork(phase + (percent >= 0 ? "… " + percent + "%" : "…"), percent);
    }

    // ------------------------------------------------------------------
    // saving
    // ------------------------------------------------------------------

    private static final class Saved {
        Uri uri;
        String name;
        long size;
        int width, height, frames;
        long durationMs;
        String mime;
        int attempts;
    }

    private static String extOf(String url) {
        String p = url;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        int d = p.lastIndexOf('.');
        String e = d >= 0 ? p.substring(d + 1).toLowerCase(Locale.US) : "";
        switch (e) {
            case "mp4": case "webm": case "jpg": case "jpeg": case "png": case "webp": case "gif":
                return e;
            default:
                return "mp4";
        }
    }

    private static String mimeOf(String ext) {
        switch (ext) {
            case "webm": return "video/webm";
            case "jpg": case "jpeg": return "image/jpeg";
            case "png": return "image/png";
            case "webp": return "image/webp";
            case "gif": return "image/gif";
            default: return "video/mp4";
        }
    }

    private Saved saveToDownloads(File gif, String ext, String mime) throws IOException {
        String name = "gifshare_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + "." + ext;
        Saved s = new Saved();
        s.mime = mime;
        s.name = name;
        s.size = gif.length();

        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Gifshare");
            cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
            ContentResolver cr = getContentResolver();
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new IOException("could not create file");
            OutputStream os = cr.openOutputStream(uri);
            if (os == null) throw new IOException("could not open file");
            try {
                copyInto(gif, os);
            } finally {
                os.close();
            }
            cv.clear();
            cv.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(uri, cv, null, null);
            s.uri = uri;
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), "Gifshare");
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("cannot create Download/Gifshare");
            File f = new File(dir, name);
            copyInto(gif, new FileOutputStream(f));
            // expose via MediaStore so other apps can read it
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DATA, f.getAbsolutePath());
            cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            try {
                Uri u = getContentResolver().insert(MediaStore.Files.getContentUri("external"), cv);
                s.uri = u;
            } catch (Throwable ignored) {
            }
        }
        return s;
    }

    private static void copyInto(File src, OutputStream os) throws IOException {
        FileInputStream in = new FileInputStream(src);
        try {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        } finally {
            in.close();
            os.close();
        }
    }

    // ------------------------------------------------------------------
    // notifications
    // ------------------------------------------------------------------

    private void ensureChannels() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CH_WORK) == null) {
            NotificationChannel c = new NotificationChannel(CH_WORK, "Conversion progress",
                    NotificationManager.IMPORTANCE_LOW);
            c.setShowBadge(false);
            nm.createNotificationChannel(c);
        }
        nm.deleteNotificationChannel("gifshare_results"); // old, noisy one
        if (nm.getNotificationChannel(CH_RESULT) == null) {
            // LOW = status bar icon only: no sound, no vibration, no pop-up
            NotificationChannel c = new NotificationChannel(CH_RESULT, "Saved GIFs",
                    NotificationManager.IMPORTANCE_LOW);
            c.setShowBadge(false);
            nm.createNotificationChannel(c);
        }
    }

    private Notification.Builder builder(String channel, String title, String text, int icon) {
        if (Build.VERSION.SDK_INT >= 26) {
            return new Notification.Builder(this, channel).setSmallIcon(icon)
                    .setContentTitle(title).setContentText(text);
        }
        return new Notification.Builder(this).setSmallIcon(icon)
                .setContentTitle(title).setContentText(text);
    }

    private Notification workNotif(String text, int pct) {
        Notification.Builder b = builder(CH_WORK, "Gifshare", text,
                android.R.drawable.stat_sys_download);
        b.setOngoing(true).setOnlyAlertOnce(true);
        if (pct >= 0) b.setProgress(100, pct, false);
        else b.setProgress(0, 0, true);
        return b.build();
    }

    private void notifyWork(String text, int pct) {
        nm().notify(ID_WORK, workNotif(text, pct));
    }

    private void notifyDone(Saved s) {
        String info = humanSize(s.size);
        if (s.width > 0) info += " · " + s.width + "×" + s.height;
        if (s.frames > 0) info += " · " + s.frames + " frames";
        if (s.attempts > 1) info += " · auto-shrunk";

        Notification.Builder b = builder(CH_RESULT, "Saved " + s.name, info,
                getResources().getIdentifier("ic_done", "drawable", getPackageName()));
        b.setAutoCancel(true);
        if (Build.VERSION.SDK_INT >= 26) b.setTimeoutAfter(20000);
        if (s.uri != null) {
            Intent v = new Intent(Intent.ACTION_VIEW);
            v.setDataAndType(s.uri, s.mime);
            v.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
            b.setContentIntent(PendingIntent.getActivity(this, 0, v, fl));
        }
        nm().notify(ID_RESULT, b.build());
    }

    private void notifyFail(Throwable t) {
        String msg = t.getMessage();
        if (msg == null || msg.isEmpty()) msg = t.getClass().getSimpleName();
        if (msg.length() > 70) msg = msg.substring(0, 70);
        Notification.Builder b = builder(CH_RESULT, "Couldn't save GIF", msg,
                android.R.drawable.stat_notify_error);
        b.setAutoCancel(true);
        nm().notify(ID_RESULT, b.build());
    }

    private NotificationManager nm() {
        return (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
    }

    private static String humanSize(long b) {
        if (b >= 1024 * 1024) return String.format(Locale.US, "%.1f MB", b / 1048576.0);
        if (b >= 1024) return (b / 1024) + " KB";
        return b + " B";
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
