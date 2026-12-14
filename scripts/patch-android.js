// გაშვება `npx cap add android`-ის შემდეგ: ამატებს ნებართვებს, Share intent-filter-ს, სერვისს და ნატიურ Java კოდს.
const fs = require('fs'), path = require('path');
const root = path.join(__dirname, '..');
const manPath = path.join(root, 'android/app/src/main/AndroidManifest.xml');
let x = fs.readFileSync(manPath, 'utf8');
if (!x.includes('DownloadService')) {
  const perms = [
    '<uses-permission android:name="android.permission.INTERNET" />',
    '<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />',
    '<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />',
    '<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" />',
    '<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />',
    '<uses-permission android:name="android.permission.WAKE_LOCK" />',
    '<uses-permission android:name="android.permission.READ_MEDIA_AUDIO" />',
    '<uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32" />',
    '<uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE" android:maxSdkVersion="28" />'
  ].filter(p => !x.includes(p.match(/android:name="([^"]+)"/)[1])).join('\n    ');
  x = x.replace('<application', perms + '\n    <application');
  const filter = `
            <intent-filter>
                <action android:name="android.intent.action.SEND" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
            </intent-filter>
        </activity>
        <service android:name=".DownloadService" android:exported="false"
            android:foregroundServiceType="dataSync|mediaPlayback" />`;
  x = x.replace('</activity>', filter);
  fs.writeFileSync(manPath, x);
}
// Android 10+ (API 29)
const vg = path.join(root, 'android/variables.gradle');
if (fs.existsSync(vg)) fs.writeFileSync(vg, fs.readFileSync(vg, 'utf8').replace(/minSdkVersion\s*=\s*\d+/, 'minSdkVersion = 29'));
const dst = path.join(root, 'android/app/src/main/java/ge/mp3downloader/app');
fs.mkdirSync(dst, { recursive: true });
for (const f of fs.readdirSync(path.join(root, 'native')))
  fs.copyFileSync(path.join(root, 'native', f), path.join(dst, f));
console.log('Android patch OK');
