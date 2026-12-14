package ge.mp3downloader.app;

import android.app.*;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

public class DownloadService extends Service {
    // Android 14/15+: სისტემა ზღუდავს dataSync სერვისის ხანგრძლივობას — სუფთად ვასრულებთ
    public void onTimeout(int startId) { stopSelf(); }
    public void onTimeout(int startId, int fgsType) { stopSelf(); }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(new NotificationChannel("mp3", "MP3 Downloader", NotificationManager.IMPORTANCE_LOW));
        String text = (i != null && i.getStringExtra("text") != null) ? i.getStringExtra("text") : "მუშაობს ფონურად";
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "mp3") : new Notification.Builder(this);
        b.setContentTitle("MP3 Downloader").setContentText(text)
         .setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true)
         .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE));
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(1, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC | ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(1, b.build());
        return START_NOT_STICKY;
    }
}
