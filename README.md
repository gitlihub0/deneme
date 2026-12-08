# Webtoon Çeviri (Android)

Libre Manga Translator eklentisinin mantığını Android'e taşıyan, **WebView tabanlı** küçük bir tarayıcı.
Bir webtoon/manga sitesini açarsın, **Çevir** düğmesini açarsın; sayfadaki görsellerin üstüne
Türkçe çeviri balonları bindirilir.

## Eklentiden farkı

Eklenti: bölge tespiti (comictextdetector ONNX) → OCR (PP-OCR / Manga-OCR) → LLM çevirisi → bindirme.
Bu uygulama telefonda ONNX/WebGPU çalıştırmak yerine **tek bir Gemini isteğiyle** hem metin
konumlarını (`box_2d`) hem çeviriyi alır. Gemini'nin ücretsiz API anahtarı yeterlidir.

## Kullanım

1. Menü (⋮) → **Ayarlar** → Gemini API anahtarını yapıştır (https://aistudio.google.com/app/api-keys).
2. Bir webtoon sayfası aç → üstteki **Çevir: KAPALI** düğmesine dokun.
3. Görseller ekrana yaklaştıkça sırayla çevrilir. Hata olursa görselde ⚠ rozeti çıkar, dokununca tekrar dener.

Sonuçlar önbelleklenir (aynı görsel + model + dil için tekrar istek atılmaz).

## Nasıl çalışır

| Parça | Görev |
|---|---|
| `assets/overlay.js` | Sayfaya enjekte edilir; büyük `<img>`'leri bulur, köprüye gönderir, gelen kutuları görselin üstüne yerleştirir ve yazıyı sığdırır |
| `MainActivity.kt` | WebView, adres çubuğu, ayarlar, JS köprüsü |
| `TranslationEngine.kt` | Görseli çerez/Referer ile indirir, parçalar, Gemini'ye gönderir, koordinatları normalize eder, önbellek |
| `ImageSlicer.kt` | Uzun şeritleri örtüşen parçalara böler |
| `GeminiClient.kt` | REST isteği, yeniden deneme, JSON ayrıştırma |

## APK derleme (GitHub Actions)

1. Bu klasörü bir GitHub deposuna it.
2. **Actions → Build APK** çalışır (veya *Run workflow*). Bitince **Artifacts → WebtoonCeviri-apk** indir.
3. `v1.0.0` gibi bir etiket (tag) atarsan APK ayrıca **Releases**'e eklenir.

APK debug imzalıdır; telefonda "bilinmeyen kaynaklardan yükleme" izniyle kurulur.
Yerelde: Android Studio ile aç → Run, ya da `gradle assembleDebug` (Gradle 8.7+, JDK 17).

## Bilinen sınırlar

- Gemini ücretsiz kotası günlük/dakikalık sınırlıdır; çok sayfa art arda çevrilirse 429 alabilirsin (otomatik yeniden dener).
- Yalnızca `<img>` ile gösterilen sayfalar çevrilir (canvas ile çizen okuyucular desteklenmez).
- Giriş gerektiren sitelerde görsel indirme için WebView çerezleri kullanılır.
- Metin yeri tahmini yapay zekâya dayanır; bazen kayabilir. Yazı boyutu Ayarlar'dan değiştirilebilir.
