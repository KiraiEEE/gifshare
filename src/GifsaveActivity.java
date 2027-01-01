package com.kiraieee.gifsave;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Plain share target: no UI. Resolves the shared link and kicks off the
 * background service, which saves the GIF and posts a notification.
 */
public class GifsaveActivity extends Activity {

    private static final int RC_PERMS = 101;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handle(getIntent());
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handle(i);
    }

    private void handle(Intent i) {
        if (i == null) {
            finish();
            return;
        }
        String action = i.getAction();
        String link = null;
        if (Intent.ACTION_SEND.equals(action)) {
            String text = i.getStringExtra(Intent.EXTRA_TEXT);
            link = LinkResolver.extractLink(text);
            if (link == null) {
                toast("No link found in shared text");
                finish();
                return;
            }
        } else if (Intent.ACTION_VIEW.equals(action) && i.getData() != null) {
            link = i.getData().toString();
        } else {
            // opened from launcher: just make sure permissions are sorted
            ensurePermissions(() -> {
                toast("Share an X/Twitter link to Gifshare");
                finish();
            });
            return;
        }
        final String l = link;
        ensurePermissions(() -> {
            GifService.start(GifsaveActivity.this, l, Options.auto());
            finish();
        });
    }

    private void ensurePermissions(Runnable then) {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        != PackageManager.PERMISSION_GRANTED) {
            need.add("android.permission.POST_NOTIFICATIONS");
        }
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission("android.permission.WRITE_EXTERNAL_STORAGE")
                        != PackageManager.PERMISSION_GRANTED) {
            need.add("android.permission.WRITE_EXTERNAL_STORAGE");
        }
        if (need.isEmpty()) {
            then.run();
            return;
        }
        pending = then;
        requestPermissions(need.toArray(new String[0]), RC_PERMS);
    }

    private Runnable pending;

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == RC_PERMS && pending != null) {
            Runnable r = pending;
            pending = null;
            r.run();
        } else {
            finish();
        }
    }

    private void toast(String s) {
        Toast.makeText(getApplicationContext(), s, Toast.LENGTH_SHORT).show();
    }
}
