package ge.mp3downloader.app;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.database.Cursor;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaCodec;
import java.nio.ByteBuffer;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.MediaStore;
import androidx.core.content.ContextCompat;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@CapacitorPlugin(name = "Downloader")
public class DownloaderPlugin extends Plugin {
    static DownloaderPlugin instance;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final Map<String, Task> tasks = new ConcurrentHashMap<>();
    private MediaPlayer player;
    private boolean ended;
    private long lastEmit;

    static class Task {
        String id = UUID.randomUUID().toString();
        String url, ia, title, name, mime = "audio/mpeg", state = "queued", error = "", uri = "";
        long done, total, speed;
        volatile boolean paused, canceled, named;
        File tmp;
        JSObject json() {
            JSObject o = new JSObject();
            o.put("id", id); o.put("name", name); o.put("state", state); o.put("error", error);
            o.put("done", done); o.put("total", total); o.put("speed", speed); o.put("uri", uri);
            return o;
        }
    }

    @Override public void load() { instance = this; }

    static void onShared(String text) {
        if (instance != null) {
            JSObject o = new JSObject();
            o.put("text", text);
            instance.notifyListeners("shared", o, true);
        }
    }

    // ---------- ჩამოტვირთვა ----------
    @PluginMethod
    public void start(PluginCall call) {
        String url = call.getString("url"), ia = call.getString("ia"), title = call.getString("title");
        if (ia == null && (url == null || !url.startsWith("https://"))) { call.reject("მხარდაჭერილია მხოლოდ https ბმულები"); return; }
        if (url != null && isYouTubeUrl(url)) { call.reject("YouTube-ის ბმულიდან აუდიოს ამოღება მხარდაჭერილი არ არის. გამოიყენეთ თქვენი აუდიოფაილი ან პირდაპირი, ნებადართული აუდიო ბმული."); return; }
        Task t = new Task();
        t.url = url; t.ia = ia; t.title = title;
        t.name = (title != null && !title.trim().isEmpty() ? clean(title) : baseName(Uri.parse(url).getLastPathSegment())) + ".mp3";
        t.tmp = new File(getContext().getCacheDir(), t.id + ".part");
        tasks.put(t.id, t);
        run(t);
        JSObject r = new JSObject(); r.put("id", t.id); call.resolve(r);
    }

    private void run(final Task t) {
        t.state = "downloading"; t.error = ""; t.paused = false; t.canceled = false;
        emit(t, true); refreshService();
        pool.execute(() -> {
            boolean keep = true;
            try {
                if (t.url == null) t.url = resolveArchive(t.ia);
                long start = t.tmp.exists() ? t.tmp.length() : 0;
                HttpURLConnection c = (HttpURLConnection) new URL(t.url).openConnection();
                c.setConnectTimeout(15000); c.setReadTimeout(20000); c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", "MP3Downloader/1.0");
                if (start > 0) c.setRequestProperty("Range", "bytes=" + start + "-");
                int code = c.getResponseCode();
                if (code != 200 && code != 206) throw new IOException("სერვერმა დააბრუნა კოდი " + code);
                String type = c.getContentType() == null ? "" : c.getContentType().split(";")[0].trim().toLowerCase();
                String ext = extFor(type, t.url);
                if (ext == null) { keep = false; throw new IOException("ბმული არ მიუთითებს აუდიო ფაილზე (" + (type.isEmpty() ? "უცნობი ტიპი" : type) + ")"); }
                if (code == 200) start = 0;
                if (!t.named) {
                    String hn = headerName(c.getHeaderField("Content-Disposition"));
                    t.name = (t.title != null && !t.title.trim().isEmpty() ? clean(t.title) : baseName(hn != null ? hn : Uri.parse(t.url).getLastPathSegment())) + "." + ext;
                    t.mime = mimeFor(ext); t.named = true;
                }
                long len = c.getContentLengthLong();
                t.total = len > 0 ? len + start : 0; t.done = start;
                try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(t.tmp, start > 0)) {
                    byte[] buf = new byte[32768]; int n;
                    long last = System.currentTimeMillis(), lastBytes = t.done;
                    while (!t.paused && !t.canceled && (n = in.read(buf)) > 0) {
                        out.write(buf, 0, n); t.done += n;
                        long now = System.currentTimeMillis();
                        if (now - last >= 500) { t.speed = (t.done - lastBytes) * 1000 / (now - last); last = now; lastBytes = t.done; emit(t, false); }
                    }
                }
                t.speed = 0;
                if (t.canceled) { t.tmp.delete(); t.state = "canceled"; }
                else if (t.paused) { t.state = "paused"; }
                else {
                    if (t.total > 0 && t.done < t.total) throw new IOException("ჩამოტვირთვა წყდება — სცადეთ გაგრძელება");
                    t.uri = save(t).toString();
                    t.tmp.delete(); t.state = "done";
                }
            } catch (Exception e) {
                t.state = "error"; t.speed = 0;
                t.error = e.getMessage() == null ? "ქსელის შეცდომა" : e.getMessage();
                if (!keep) t.tmp.delete();
            }
            emit(t, true); refreshService();
        });
    }

    private Uri save(Task t) throws IOException {
        ContentResolver r = getContext().getContentResolver();
        ContentValues v = new ContentValues();
        String name = t.name;
        v.put(MediaStore.MediaColumns.MIME_TYPE, t.mime);
        if (Build.VERSION.SDK_INT >= 29) {
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Music/MyMP3Downloader");
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        } else {
            File d = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "MyMP3Downloader");
            d.mkdirs();
            int k = 1; String stem = name.substring(0, name.lastIndexOf('.')), ex = name.substring(name.lastIndexOf('.'));
            while (new File(d, name).exists()) name = stem + " (" + (k++) + ")" + ex;
            v.put(MediaStore.MediaColumns.DATA, new File(d, name).getAbsolutePath());
        }
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        Uri u = r.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
        if (u == null) throw new IOException("ფაილის შენახვა ვერ მოხერხდა");
        try (InputStream in = new FileInputStream(t.tmp); OutputStream out = r.openOutputStream(u)) {
            byte[] b = new byte[65536]; int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        } catch (Exception e) {
            r.delete(u, null, null);
            throw new IOException("ფაილის ჩაწერა ვერ მოხერხდა");
        }
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues x = new ContentValues();
            x.put(MediaStore.MediaColumns.IS_PENDING, 0);
            r.update(u, x, null, null);
        }
        return u;
    }

    @PluginMethod public void pause(PluginCall c) { Task t = tasks.get(c.getString("id")); if (t != null) t.paused = true; c.resolve(); }
    @PluginMethod public void resume(PluginCall c) {
        Task t = tasks.get(c.getString("id"));
        if (t != null && ("paused".equals(t.state) || "error".equals(t.state))) run(t);
        c.resolve();
    }
    @PluginMethod public void cancel(PluginCall c) {
        Task t = tasks.get(c.getString("id"));
        if (t != null) {
            t.canceled = true;
            if (!"downloading".equals(t.state)) { t.tmp.delete(); t.state = "canceled"; emit(t, true); }
        }
        c.resolve();
    }
    @PluginMethod public void list(PluginCall c) {
        JSArray a = new JSArray();
        for (Task t : tasks.values()) a.put(t.json());
        JSObject r = new JSObject(); r.put("items", a); c.resolve(r);
    }
    @PluginMethod public void clearFinished(PluginCall c) {
        for (Task t : tasks.values()) if ("done".equals(t.state) || "canceled".equals(t.state)) tasks.remove(t.id);
        c.resolve();
    }

    // ---------- ტელეფონიდან აუდიოფაილის იმპორტი ----------
    @PluginMethod
    public void pickAudio(PluginCall call) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(call, intent, "pickAudioResult"); }
        catch (ActivityNotFoundException e) { call.reject("ფაილის არჩევის ფანჯარა მიუწვდომელია"); }
    }

    @com.getcapacitor.annotation.ActivityCallback
    private void pickAudioResult(PluginCall call, com.getcapacitor.ActivityResult result) {
        if (result == null || result.getResultCode() != android.app.Activity.RESULT_OK || result.getData() == null || result.getData().getData() == null) {
            call.reject("ფაილი არ აგირჩევიათ"); return;
        }
        Uri source = result.getData().getData();
        try { getContext().getContentResolver().takePersistableUriPermission(source, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) {}
        pool.execute(() -> {
            Uri saved = null;
            try {
                ContentResolver resolver = getContext().getContentResolver();
                String display = "audio"; String mime = resolver.getType(source);
                try (Cursor c = resolver.query(source, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                    if (c != null && c.moveToFirst()) { int ix = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME); if (ix >= 0) display = c.getString(ix); }
                }
                String ext = extensionForImport(display, mime); String name = baseName(display) + "." + ext;
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, name); values.put(MediaStore.MediaColumns.MIME_TYPE, mimeFor(ext));
                if (Build.VERSION.SDK_INT >= 29) { values.put(MediaStore.MediaColumns.RELATIVE_PATH, "Music/MyMP3Downloader"); values.put(MediaStore.MediaColumns.IS_PENDING, 1); }
                else { File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "MyMP3Downloader"); dir.mkdirs(); values.put(MediaStore.MediaColumns.DATA, new File(dir, name).getAbsolutePath()); }
                saved = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values);
                if (saved == null) throw new IOException("ფაილის შექმნა ვერ მოხერხდა");
                try (InputStream in = resolver.openInputStream(source); OutputStream out = resolver.openOutputStream(saved)) {
                    if (in == null || out == null) throw new IOException("ფაილის წაკითხვა ან ჩაწერა ვერ მოხერხდა");
                    byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) out.write(b, 0, n);
                }
                if (Build.VERSION.SDK_INT >= 29) { ContentValues done = new ContentValues(); done.put(MediaStore.MediaColumns.IS_PENDING, 0); resolver.update(saved, done, null, null); }
                JSObject response = new JSObject(); response.put("uri", saved.toString()); response.put("name", name); call.resolve(response);
            } catch (Exception e) {
                if (saved != null) try { getContext().getContentResolver().delete(saved, null, null); } catch (Exception ignored) {}
                call.reject("იმპორტი ვერ მოხერხდა: " + (e.getMessage() == null ? "უცნობი შეცდომა" : e.getMessage()));
            }
        });
    }

    private static String extensionForImport(String name, String mime) throws IOException {
        String lower = name == null ? "" : name.toLowerCase(); int dot = lower.lastIndexOf('.');
        if (dot >= 0) { String e = lower.substring(dot + 1); if (mimeFor(e) != null) return e; }
        if (mime != null) {
            if (mime.equals("audio/mpeg")) return "mp3";
            if (mime.equals("audio/mp4") || mime.equals("audio/x-m4a")) return "m4a";
            if (mime.equals("audio/aac")) return "aac"; if (mime.equals("audio/ogg")) return "ogg";
            if (mime.equals("audio/wav") || mime.equals("audio/x-wav")) return "wav";
            if (mime.equals("audio/flac") || mime.equals("audio/x-flac")) return "flac";
        }
        throw new IOException("მხარდაჭერილია MP3, M4A, AAC, OGG, WAV და FLAC ფაილები");
    }

    private static boolean isYouTubeUrl(String value) {
        try { String host = Uri.parse(value).getHost(); if (host == null) return false; host = host.toLowerCase();
            return host.equals("youtu.be") || host.equals("youtube.com") || host.endsWith(".youtube.com") || host.equals("youtube-nocookie.com") || host.endsWith(".youtube-nocookie.com");
        } catch (Exception e) { return false; }
    }


    // ---------- ვიდეოდან აუდიოს ამოღება (AAC/M4A, რემუქსი) ----------
    @PluginMethod
    public void pickVideoForAudio(PluginCall call) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("video/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(call, intent, "pickVideoForAudioResult"); }
        catch (ActivityNotFoundException e) { call.reject("ვიდეოს არჩევის ფანჯარა მიუწვდომელია"); }
    }

    @com.getcapacitor.annotation.ActivityCallback
    private void pickVideoForAudioResult(PluginCall call, com.getcapacitor.ActivityResult result) {
        if (result == null || result.getResultCode() != android.app.Activity.RESULT_OK ||
            result.getData() == null || result.getData().getData() == null) {
            call.reject("ვიდეო არ აგირჩევიათ"); return;
        }
        Uri source = result.getData().getData();
        try { getContext().getContentResolver().takePersistableUriPermission(source, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
        catch (Exception ignored) {}
        pool.execute(() -> {
            File temp = new File(getContext().getCacheDir(), "extract_" + UUID.randomUUID() + ".m4a");
            MediaExtractor extractor = new MediaExtractor();
            MediaMuxer muxer = null;
            boolean muxerStarted = false;
            try {
                String sourceName = "ვიდეო";
                try (Cursor c = getContext().getContentResolver().query(source,
                    new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                    if (c != null && c.moveToFirst()) {
                        int ix = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                        if (ix >= 0 && c.getString(ix) != null) sourceName = c.getString(ix);
                    }
                }
                try (android.os.ParcelFileDescriptor pfd =
                    getContext().getContentResolver().openFileDescriptor(source, "r")) {
                    if (pfd == null) throw new IOException("ვიდეოს გახსნა ვერ მოხერხდა");
                    extractor.setDataSource(pfd.getFileDescriptor());
                    int audioTrack = -1;
                    MediaFormat audioFormat = null;
                    for (int i = 0; i < extractor.getTrackCount(); i++) {
                        MediaFormat f = extractor.getTrackFormat(i);
                        String mime = f.getString(MediaFormat.KEY_MIME);
                        if (mime != null && mime.startsWith("audio/")) {
                            audioTrack = i; audioFormat = f; break;
                        }
                    }
                    if (audioTrack < 0) throw new IOException("ამ ვიდეოში აუდიოტრეკი ვერ მოიძებნა");
                    String mime = audioFormat.getString(MediaFormat.KEY_MIME);
                    if (!"audio/mp4a-latm".equals(mime)) {
                        throw new IOException("ამ ვიდეოს აუდიოკოდეკის პირდაპირ M4A-ში შენახვა არ არის მხარდაჭერილი. საჭიროა AAC აუდიოტრეკი.");
                    }
                    muxer = new MediaMuxer(temp.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                    int outTrack = muxer.addTrack(audioFormat);
                    muxer.start(); muxerStarted = true;
                    extractor.selectTrack(audioTrack);
                    ByteBuffer buffer = ByteBuffer.allocate(1024 * 1024);
                    MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                    while (true) {
                        info.offset = 0;
                        info.size = extractor.readSampleData(buffer, 0);
                        if (info.size < 0) break;
                        info.presentationTimeUs = extractor.getSampleTime();
                        info.flags = extractor.getSampleFlags();
                        muxer.writeSampleData(outTrack, buffer, info);
                        extractor.advance();
                    }
                }
                if (muxerStarted) { muxer.stop(); muxerStarted = false; }
                muxer.release(); muxer = null;
                if (!temp.exists() || temp.length() <= 0) throw new IOException("აუდიოს ამოღება ვერ მოხერხდა");
                String base = baseName(sourceName);
                String filename = base + ".m4a";
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, filename);
                values.put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4");
                if (Build.VERSION.SDK_INT >= 29) {
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH, "Music/MyMP3Downloader");
                    values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                } else {
                    File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "MyMP3Downloader");
                    dir.mkdirs();
                    values.put(MediaStore.MediaColumns.DATA, new File(dir, filename).getAbsolutePath());
                }
                ContentResolver resolver = getContext().getContentResolver();
                Uri saved = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values);
                if (saved == null) throw new IOException("შედეგის შენახვა ვერ მოხერხდა");
                try (InputStream in = new FileInputStream(temp); OutputStream out = resolver.openOutputStream(saved)) {
                    if (out == null) throw new IOException("შედეგის ჩაწერა ვერ მოხერხდა");
                    byte[] b = new byte[65536]; int n;
                    while ((n = in.read(b)) > 0) out.write(b, 0, n);
                } catch (Exception e) {
                    resolver.delete(saved, null, null);
                    throw e;
                }
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    resolver.update(saved, done, null, null);
                }
                JSObject response = new JSObject();
                response.put("uri", saved.toString()); response.put("name", filename);
                call.resolve(response);
            } catch (Exception e) {
                call.reject("ვიდეოდან აუდიოს ამოღება ვერ მოხერხდა: " +
                    (e.getMessage() == null ? "უცნობი შეცდომა" : e.getMessage()));
            } finally {
                try { extractor.release(); } catch (Exception ignored) {}
                if (muxer != null) {
                    try { if (muxerStarted) muxer.stop(); } catch (Exception ignored) {}
                    try { muxer.release(); } catch (Exception ignored) {}
                }
                if (temp.exists()) temp.delete();
            }
        });
    }

    // ---------- ბიბლიოთეკა ----------
    @PluginMethod
    public void library(PluginCall call) {
        String sel; String[] args;
        if (Build.VERSION.SDK_INT >= 29) { sel = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?"; args = new String[]{"Music/MyMP3Downloader/%"}; }
        else { sel = MediaStore.MediaColumns.DATA + " LIKE ?"; args = new String[]{"%/MyMP3Downloader/%"}; }
        JSArray a = new JSArray();
        try (Cursor q = getContext().getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Audio.Media._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED},
                sel, args, null)) {
            while (q != null && q.moveToNext()) {
                JSObject o = new JSObject();
                o.put("uri", ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, q.getLong(0)).toString());
                o.put("name", q.getString(1)); o.put("size", q.getLong(2)); o.put("date", q.getLong(3) * 1000);
                a.put(o);
            }
        } catch (Exception e) { call.reject("ბიბლიოთეკის წაკითხვა ვერ მოხერხდა — შეამოწმეთ ნებართვები"); return; }
        JSObject r = new JSObject(); r.put("items", a); call.resolve(r);
    }

    @PluginMethod
    public void remove(PluginCall call) {
        try {
            int n = getContext().getContentResolver().delete(Uri.parse(call.getString("uri")), null, null);
            if (n > 0) call.resolve(); else call.reject("ფაილი ვერ წაიშალა");
        } catch (Exception e) { call.reject("ფაილის წაშლა ვერ მოხერხდა"); }
    }

    @PluginMethod
    public void share(PluginCall call) {
        Intent s = new Intent(Intent.ACTION_SEND);
        s.setType("audio/*");
        s.putExtra(Intent.EXTRA_STREAM, Uri.parse(call.getString("uri")));
        s.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        getActivity().startActivity(Intent.createChooser(s, "გაზიარება"));
        call.resolve();
    }

    // ---------- დაკვრა (ფონზეც, სერვისის წყალობით) ----------
    @PluginMethod
    public void play(PluginCall call) {
        try {
            if (player != null) player.release();
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            player.setDataSource(getContext(), Uri.parse(call.getString("uri")));
            player.setWakeMode(getContext(), PowerManager.PARTIAL_WAKE_LOCK);
            player.setOnCompletionListener(m -> { ended = true; refreshService(); });
            player.prepare(); ended = false; player.start();
            refreshService(); call.resolve();
        } catch (Exception e) { call.reject("ფაილის დაკვრა ვერ მოხერხდა"); }
    }
    @PluginMethod public void toggle(PluginCall c) {
        if (player != null) { if (player.isPlaying()) player.pause(); else player.start(); }
        refreshService(); c.resolve();
    }
    @PluginMethod public void seek(PluginCall c) {
        if (player != null) player.seekTo(c.getInt("ms", 0));
        c.resolve();
    }
    @PluginMethod public void playerState(PluginCall c) {
        JSObject r = new JSObject();
        boolean has = player != null && !ended;
        r.put("playing", has && player.isPlaying());
        r.put("pos", has ? player.getCurrentPosition() : 0);
        r.put("dur", player != null ? player.getDuration() : 0);
        r.put("ended", ended); ended = false;
        c.resolve(r);
    }

    // ---------- დამხმარე ----------
    private void emit(Task t, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastEmit < 400) return;
        lastEmit = now; notifyListeners("progress", t.json());
    }

    private void refreshService() {
        try {
            int active = 0;
            for (Task t : tasks.values()) if ("downloading".equals(t.state)) active++;
            boolean playing = player != null && !ended && player.isPlaying();
            Intent i = new Intent(getContext(), DownloadService.class);
            if (active > 0 || playing) {
                i.putExtra("text", active > 0 ? "ჩამოტვირთვა მიმდინარეობს (" + active + ")" : "მუსიკა უკრავს");
                ContextCompat.startForegroundService(getContext(), i);
            } else getContext().stopService(i);
        } catch (Exception ignored) {}
    }

    // ---------- ძებნა (მხოლოდ ღია ლიცენზიის წყაროები) ----------
    @PluginMethod
    public void search(final PluginCall call) {
        final String q = call.getString("q", "").trim();
        final String src = call.getString("source", "openverse");
        if (q.isEmpty()) { call.reject("შეიყვანეთ საძიებო სიტყვა"); return; }
        pool.execute(() -> {
            try {
                JSArray out = new JSArray();
                if (src.equals("archive")) {
                    String query = "(" + q.replace("\"", "") + ") AND mediatype:audio AND licenseurl:*creativecommons*";
                    String body = httpGet("https://archive.org/advancedsearch.php?q=" + URLEncoder.encode(query, "UTF-8")
                        + "&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=creator&fl%5B%5D=licenseurl&rows=20&output=json");
                    JSONArray d = new JSONObject(body).getJSONObject("response").getJSONArray("docs");
                    for (int i = 0; i < d.length(); i++) {
                        JSONObject o = d.getJSONObject(i);
                        JSObject r = new JSObject();
                        r.put("ia", o.optString("identifier")); r.put("title", str(o.opt("title")));
                        r.put("artist", str(o.opt("creator"))); r.put("license", licName(str(o.opt("licenseurl"))));
                        out.put(r);
                    }
                } else {
                    String body = httpGet("https://api.openverse.org/v1/audio/?page_size=20&q=" + URLEncoder.encode(q, "UTF-8"));
                    JSONArray d = new JSONObject(body).getJSONArray("results");
                    for (int i = 0; i < d.length(); i++) {
                        JSONObject o = d.getJSONObject(i);
                        String u = o.optString("url");
                        if (!u.startsWith("https://")) continue;
                        String lic = o.optString("license"), ver = o.optString("license_version");
                        JSObject r = new JSObject();
                        r.put("url", u); r.put("title", str(o.opt("title"))); r.put("artist", str(o.opt("creator")));
                        r.put("duration", o.optLong("duration", 0));
                        r.put("license", lic.equals("pdm") ? "Public Domain" : lic.equals("cc0") ? "CC0" : "CC " + lic.toUpperCase() + " " + ver);
                        out.put(r);
                    }
                }
                JSObject res = new JSObject(); res.put("items", out); call.resolve(res);
            } catch (IOException e) {
                call.reject("ძებნა ვერ მოხერხდა: " + e.getMessage());
            } catch (Exception e) {
                call.reject("ძებნა ვერ მოხერხდა — უცნობი პასუხი სერვერისგან");
            }
        });
    }

    private static String httpGet(String u) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", "MP3Downloader/1.0 (Android)");
        c.setRequestProperty("Accept", "application/json");
        int code = c.getResponseCode();
        if (code != 200) throw new IOException("სერვერმა დააბრუნა კოდი " + code);
        try (InputStream in = c.getInputStream(); ByteArrayOutputStream o = new ByteArrayOutputStream()) {
            byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toString("UTF-8");
        }
    }

    private static String resolveArchive(String id) throws IOException {
        try {
            JSONArray f = new JSONObject(httpGet("https://archive.org/metadata/" + URLEncoder.encode(id, "UTF-8"))).getJSONArray("files");
            String best = null;
            for (int i = 0; i < f.length(); i++) {
                JSONObject o = f.getJSONObject(i);
                String n = o.optString("name");
                if (!n.toLowerCase().endsWith(".mp3")) continue;
                if (best == null) best = n;
                if (o.optString("format").equals("VBR MP3")) { best = n; break; }
            }
            if (best == null) throw new IOException("ამ ჩანაწერში MP3 ფაილი არ მოიძებნა");
            StringBuilder sb = new StringBuilder("https://archive.org/download/" + URLEncoder.encode(id, "UTF-8"));
            for (String seg : best.split("/")) sb.append('/').append(URLEncoder.encode(seg, "UTF-8").replace("+", "%20"));
            return sb.toString();
        } catch (org.json.JSONException e) { throw new IOException("ჩანაწერის წაკითხვა ვერ მოხერხდა"); }
    }

    private static String str(Object o) {
        if (o instanceof JSONArray) o = ((JSONArray) o).opt(0);
        return o == null || o == JSONObject.NULL ? "" : o.toString();
    }

    private static String licName(String url) {
        if (url == null || url.isEmpty()) return "";
        if (url.contains("publicdomain")) return "Public Domain";
        Matcher m = Pattern.compile("licenses/([a-z\\-]+)/([0-9.]+)").matcher(url);
        return m.find() ? "CC " + m.group(1).toUpperCase() + " " + m.group(2) : "Creative Commons";
    }

    private static String clean(String n) {
        n = n.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (n.length() > 120) n = n.substring(0, 120).trim();
        return n.isEmpty() ? "audio" : n;
    }

    private static String headerName(String cd) {
        if (cd == null) return null;
        Matcher m = Pattern.compile("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?", Pattern.CASE_INSENSITIVE).matcher(cd);
        if (!m.find()) return null;
        try { return URLDecoder.decode(m.group(1).trim(), "UTF-8"); } catch (Exception e) { return m.group(1).trim(); }
    }

    private static String baseName(String n) {
        if (n == null) n = "audio";
        int i = n.lastIndexOf('.');
        if (i > 0 && n.length() - i <= 5) n = n.substring(0, i);
        n = n.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        return n.isEmpty() ? "audio" : n;
    }

    private static String urlExt(String url) {
        String p = Uri.parse(url).getPath(); if (p == null) return null;
        int i = p.lastIndexOf('.'); if (i < 0) return null;
        String e = p.substring(i + 1).toLowerCase();
        return mimeFor(e) != null ? e : null;
    }

    private static String extFor(String type, String url) {
        switch (type) {
            case "audio/mpeg": case "audio/mp3": return "mp3";
            case "audio/mp4": case "audio/x-m4a": case "audio/m4a": return "m4a";
            case "audio/aac": return "aac";
            case "audio/ogg": case "application/ogg": return "ogg";
            case "audio/wav": case "audio/x-wav": case "audio/wave": return "wav";
            case "audio/flac": case "audio/x-flac": return "flac";
        }
        if (type.isEmpty() || type.equals("application/octet-stream") || type.equals("binary/octet-stream") || type.startsWith("audio/")) return urlExt(url);
        return null;
    }

    private static String mimeFor(String e) {
        switch (e) {
            case "mp3": return "audio/mpeg"; case "m4a": return "audio/mp4"; case "aac": return "audio/aac";
            case "ogg": return "audio/ogg"; case "wav": return "audio/wav"; case "flac": return "audio/flac";
        }
        return null;
    }
}
