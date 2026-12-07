# Webtoon Çevirmen (Android)

Webtoon sayfalarındaki İngilizce balonları okuyup Türkçeye çeviren, **tamamen telefonda çalışan** uygulama.
Bilgisayar ya da Python sunucusu gerekmez.

- **OCR:** Google ML Kit (cihaz üstü, çevrimdışı çalışır)
- **Balon gruplama / renk örnekleme:** eski `server.py` mantığının Kotlin portu (`Vision.kt`)
- **Metin temizliği:** OCR hataları çeviriden önce düzeltilir, bozuk okunmuş satırlar atılır (`TextCleanup.kt`)
- **Çeviri (ayarlardan seçilir, hepsi internet ister):**
  - Google Translate: ücretsiz, balon başına ayrı istek
  - DeepL: anahtar gerekir, bir parçadaki bütün balonlar tek istekte
  - Yapay zekâ modeli (Claude ya da Gemini): kendi API anahtarın gerekir, bir parçadaki bütün balonlar bağlamıyla tek istekte
- **Sayfa katmanı:** eklentideki `content.js` aynen kullanılır (`assets/content.js`), `shim.js` ile uygulamaya bağlanır

## APK'yı GitHub'da derleme

1. GitHub'da yeni bir **boş** depo oluştur (ör. `webtoon-ceviri`).
2. Bu klasörde terminal aç:
   ```
   git init
   git add .
   git commit -m "ilk sürüm"
   git branch -M main
   git remote add origin https://github.com/KULLANICI_ADIN/webtoon-ceviri.git
   git push -u origin main
   ```
   (Web arayüzünden yüklersen `.github/workflows/build.yml` dosyasının yüklendiğinden emin ol; noktayla başlayan klasörler bazen atlanır.)
3. Depoda **Actions** sekmesine gir. "APK derle" iş akışı push ile otomatik başlar (yoksa **Run workflow**).
4. İş bitince (~5-8 dk) çalıştırmanın sayfasında **Artifacts → webtoon-ceviri-apk** indir, zip'ten `app-debug.apk` çıkar.
5. Telefonda APK'yı aç, "bilinmeyen kaynaklardan yüklemeye izin ver" de, kur.

## Kullanım
- Üstteki çubuktan siteye git (varsayılan webtoons.com), bölümü aç.
- **Çeviri: AÇIK/KAPALI** düğmesi çeviriyi açıp kapatır.
- ⚙ Ayarlar: arka plan ön çevirisi, çeviri motoru, DeepL anahtarı, yapay zekâ sağlayıcısı + anahtarı + model adı (boşsa varsayılan). Anahtarlar yalnızca uygulamanın kendi özel depolamasında tutulur.
- Seçilen motor hata verirse (anahtar yanlış, kota doldu vb.) kısa bir uyarı çıkar ve o parça Google ile çevrilir.

## Bilinen sınırlar (v1)
- Paddle sürümündeki "kurtarma geçişi" (kapalı balon şekillerini büyütüp tekrar okuma) OpenCV gerektirdiği için taşınmadı.
- ML Kit, PaddleOCR'dan farklı davranır; bazı balonlar kaçabilir ya da farklı bölünebilir. Örnek görsellerle gruplama eşiklerini (`Vision.kt`) ayarlayabiliriz.
- Sadece Latin harfli (İngilizce) metin okunur.
- Sadece `<img>` olarak yüklenen görseller işlenir (canvas / blob / data görselleri atlanır; eklentideki davranışla aynı).
- Debug imzalı APK'dır; Play Store için değil, kendi kullanımın içindir.
