# Özellik kontrol listesi

Kaynak: Libre Manga Translator 1.0.6.42 (.xpi) incelemesi. Liste arayüz metinlerinden ve koddan çıkarıldı;
kodun kalanı tarandıkça tamamlanacak. İşaretler: [x] yapıldı, [ ] yapılacak.

## 1. aşama – İskelet
- [x] Uygulama içi tarayıcı (adres çubuğu, yenile, ilerleme, geri)
- [x] Türkçe ayarlar ekranı (anında kayıt)
- [x] Kaynak/hedef dil seçimi ve değiştirme (⇄)
- [x] Uygulama içi güncelleme (GitHub Release) ve imzalı sürüm iş akışı
- [x] Debug APK iş akışı (build.yml)

## 2. aşama – Görsel yakalama ve OCR  (yazıldı, telefonda test bekliyor)
- [~] Sayfadaki görselleri bulma, parçalama, kaydırmaya göre öncelikli işleme (content.js)
- [~] Görsel indirme (WebView çerezi + Referer) ve önbellek
- [~] Android ML Kit OCR (cihaz üstü, Latin harfleri) – değiştirilebilir OCR arayüzü (OcrEngine)
- [~] Balon gruplama, renk örnekleme, OCR hata düzeltme; bu aşamada sayfada okunan metin gösterilir (çeviri 4. aşamada)
- [ ] OCR motoru seçimi (ML Kit / PaddleOCR / manga-ocr / Pororo) – yeni motorlar 3 ve 5. aşamada
- [ ] ML Kit'in Latin dışı yazıları (Japonca, Korece, Çince, Devanagari) – isteğe bağlı, APK boyutunu büyütür

## 3. aşama – Tespit, silme, geri yazma
- [ ] ONNX Runtime Android entegrasyonu
- [ ] Balon tespiti: RT-DETR / ComicTextDetector (~80 MB)
- [ ] Modlar: "Bubble & free text (Fast)", "Boxes + segmentation mask"
- [ ] "Review boxes first" (kutuları önce incele), kutu inceltmeyi atlama
- [ ] Yazı silme: hızlı kenar karışımı, Telea merdiveni, LaMa (~197 MB)
- [ ] Kalite kontrolü: zorla boya / dokunmadan bırak
- [ ] Çeviriyi görsele yazma, yazı tipleri, kendi yazı tipini yükleme (ttf/otf/woff/woff2)

## 4. aşama – Çeviri motorları
- [ ] Gemini (kendi API anahtarı)
- [ ] Sunucu LLM'leri: Ollama, LM Studio, llama.cpp, KoboldCpp, Jan, LocalAI, Unsloth, Cherry Studio
- [ ] reasoning_effort, bağlam penceresi, çeviri düzeltme geçişi
- [ ] Seri bağlamı: özet, karakter sözlüğü, sayfa geçmişi, seri başlığı geçersiz kılma

## 5. aşama – Modeller ve kalan özellikler
- [ ] Model indirme ekranı (duraklat, devam, durdur, önbellek silme)
- [ ] OCR dil paketleri (Latin, Arapça, Çince, Korece, Yunanca, Hintçe, Tamilce, Teluguca, Tayca, ESlav, İngilizce)
- [ ] Language Gate (dil denetimi, ~3.7 MB)
- [ ] Site kuralları (yapay zekâyla kural üretme dahil)
- [ ] Yerel LLM (Qwen3.5-4B, tiny-aya) – llama.cpp/JNI, en riskli parça
