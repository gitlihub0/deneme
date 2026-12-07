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
4. Bu iş akışı yalnızca deneme (debug) APK'sı üretir. Kalıcı kullanım için aşağıdaki **sürüm yayınlama** adımlarını izle.

## Sürüm yayınlama ve uygulama içi güncelleme

Uygulama, GitHub'daki **en son Release**'e bakar; yeni sürüm varsa açılışta (6 saatte bir) ya da
⚙ Ayarlar → **Güncellemeleri denetle** ile "Yeni sürüm" penceresi çıkar, **Güncelle**'ye basınca APK
indirilir ve Android kurucusu açılır. (Depo herkese açık olmalı.)

### Tek seferlik kurulum: imza anahtarı
Güncellemenin eski sürümün üstüne kurulabilmesi için her sürüm aynı anahtarla imzalanmalıdır.
Anahtarı bir kez üret ve depoya **secret** olarak ekle:

```
keytool -genkeypair -keystore webtoon-release.jks -storetype PKCS12 -alias webtoon \
  -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 webtoon-release.jks      # çıktıyı KEYSTORE_BASE64 olarak kullan
```

Depo → **Settings → Secrets and variables → Actions** altında şu 4 secret'ı ekle:
`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
`.jks` dosyasını depoya yükleme, güvenli yerde yedekle (kaybedersen güncelleme zinciri kopar).

### Yeni sürüm çıkarma
```
git tag v1.0.1
git push origin v1.0.1
```
GitHub'daki **Sürüm yayınla** iş akışı imzalı APK'yı derler ve `v1.0.1` adıyla Release oluşturur
(sürüm notları otomatik üretilir; sonradan Releases sayfasından düzenleyebilirsin).
Sürüm numarası etiketten alınır; her yeni etiket bir öncekinden büyük olmalıdır.

> Not: debug imzalı eski APK'yı kullanıyorsan, ilk imzalı sürümü kurmadan önce eskisini **bir kez kaldırman** gerekir
> (imza farklı olduğu için üstüne kurulmaz). Sonraki güncellemeler uygulama içinden sorunsuz çalışır.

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
- Play Store için değil, kendi kullanımın içindir (sürümler kendi anahtarınla imzalanır).
