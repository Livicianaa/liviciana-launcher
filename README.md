# Liviciana Launcher

Android için iOS tarzı kontrol merkezi, bildirim paneli ve kilit ekranı olan sade bir launcher. Root gerektirmez.

A minimal Android launcher with an iOS-style control center, notification shade and lock screen. No root required. UI is in Turkish.

<p>
  <img src="docs/screenshots/control-center.png" width="300" alt="Kontrol merkezi">
  <img src="docs/screenshots/notifications.png" width="300" alt="Bildirim paneli">
</p>

## Özellikler

- **Kontrol merkezi** (sağ üstten çek): uçak modu, mobil veri, Wi-Fi, Bluetooth, medya kartı, parlaklık ve ses kaydırıcıları, döndürme kilidi, sessiz mod, Rahatsız Etme, fener, konum, erişim noktası. Uzun basınca ilgili ayar paneli açılır.
- **Bildirim paneli** (sol üstten çek): bulanık arka plan, genişletilebilir kartlar (tam metin, mesajlaşma geçmişi, büyük resim), bildirim aksiyonları ve panelden yanıt.
- **Durum başlığı**: iki panelde de saat, tarih, sinyal ve pil.
- **Sistem geneli panel**: erişilebilirlik servisi sayesinde paneller her uygulamanın üstünde açılır.
- **Ana ekran**: video duvar kâğıdı, sık kullanılan uygulamalar, A-Z uygulama listesi, ikon paketi desteği.
- **Bakış sayfası**: hava durumu (Open-Meteo), pil, depolama, sistem bilgisi, medya ve widget kartları.
- **Kilit ekranı**: kendi kilit ekranı, video arka plan.

## Kurulum

```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Bazı özellikler için ADB ile izin verilmesi gerekir:

```bash
adb shell pm grant me.liviciana.launcher android.permission.WRITE_SECURE_SETTINGS
adb shell pm grant me.liviciana.launcher android.permission.DUMP
adb shell appops set me.liviciana.launcher WRITE_SETTINGS allow
adb shell settings put secure enabled_accessibility_services me.liviciana.launcher/me.liviciana.launcher.ShadeAccessibilityService
adb shell settings put secure accessibility_enabled 1
```

Son iki komut, açık olan diğer erişilebilirlik servislerini kapatır. Başka servis kullanıyorsan servisi Ayarlar > Erişilebilirlik'ten aç.

Bildirim paneli için Ayarlar'dan bildirim erişimi izni ver.

## Notlar

- Realme C25Y (Android 11, realme UI) üzerinde geliştirildi ve test edildi. Diğer cihazlarda bazı sistem kutucukları farklı davranabilir.
- Varsayılan video duvar kâğıtları repoda yok. `app/src/main/assets/home_default.mp4` ve `lock_default.mp4` olarak kendi videonu koyabilir ya da uygulama içinden seçebilirsin.

## Lisans

MIT

Created by Liviciana
