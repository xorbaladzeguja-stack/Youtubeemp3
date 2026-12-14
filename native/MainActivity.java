package ge.mp3downloader.app;

import android.Manifest;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import androidx.core.app.ActivityCompat;
import com.getcapacitor.BridgeActivity;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(DownloaderPlugin.class);
        super.onCreate(savedInstanceState);
        handleShare(getIntent());   // ცივი სტარტი
        List<String> p = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) {
            p.add(Manifest.permission.READ_MEDIA_AUDIO);
            p.add(Manifest.permission.POST_NOTIFICATIONS);
        } else {
            p.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            if (Build.VERSION.SDK_INT <= 28) p.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
        ActivityCompat.requestPermissions(this, p.toArray(new String[0]), 1);
    }

    @Override
    protected void onNewIntent(Intent intent) {   // აპი უკვე გახსნილია
        super.onNewIntent(intent);
        setIntent(intent);
        handleShare(intent);
    }

    private void handleShare(Intent i) {
        if (i != null && Intent.ACTION_SEND.equals(i.getAction()) && i.getType() != null && i.getType().startsWith("text/")) {
            String t = i.getStringExtra(Intent.EXTRA_TEXT);
            if (t != null) DownloaderPlugin.onShared(t);
            setIntent(new Intent());
        }
    }
}
