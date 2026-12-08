# Webtoon Çevirmen (Android) – v2

Libre Manga Translator eklentisinin özelliklerini Android'e taşıyan, sıfırdan yazılmış uygulama.
Aşama aşama geliştiriliyor; ilerleme için `FEATURES.md`'ye bak.

**Şu an (2. aşama):** tarayıcı, Türkçe ayarlar, dil seçimi, güncelleme ve sayfadaki görsellerin ML Kit ile okunması.
Okunan metin balonun üstünde gösterilir (çeviri 4. aşamada gelecek). Şimdilik yalnızca Latin harfli kaynak diller okunur.

`applicationId` eski sürümle aynıdır (`com.webtoon.ceviri`). Aynı imza anahtarıyla imzalanırsa
yeni APK eski uygulamanın üstüne kurulur.

## GitHub'da derleme
1. Boş bir GitHub deposu oluştur, bu klasörü `git push` ile yükle (`.github` klasörünün yüklendiğinden emin ol).
2. **Actions → APK derle (deneme)** push'ta otomatik çalışır; APK, çalıştırmanın **Artifacts** bölümündedir.
3. Kalıcı kullanım ve uygulama içi güncelleme için eski README'deki imza anahtarı adımları aynen geçerlidir:
   `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` secret'larını ekle,
   sonra `git tag v2.0.0 && git push origin v2.0.0` ile imzalı sürüm yayınla.
   Etiketteki sürüm numarası, yüklü olandan büyük olmalıdır.

Not: Depoda `gradlew` yok; iş akışları Gradle 8.9'u kendisi kurar. Android Studio ile açarsan
Gradle sürümünü 8.9 seç.
