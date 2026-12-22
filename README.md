# Binary FTP Yükleyici

Binary dosyaları seçen, özelliklerini gösteren ve FTP ile gömülü (embedded) cihaza yükleyen JavaFX uygulaması.

## Gereksinimler

- Maven 3.6.3+
- JavaFX içeren bir **Java 8** JDK: Oracle JDK 8, Azul Zulu 8 **FX** veya BellSoft Liberica 8 **Full**.
  Çoğu OpenJDK 8 dağıtımında JavaFX yoktur; derleme `package javafx... does not exist` hatası verirse nedeni budur.

Java 11 ve sonrasıyla da derlenir; bu durumda JavaFX, Maven tarafından otomatik indirilir.

## Derleme ve çalıştırma

```bash
mvn package
```

```bash
java -jar target/ftp-yukleyici.jar
```

## Kullanım

1. **Dosya seç…** ile bir veya daha çok dosya seçin ya da dosyaları listeye sürükleyin.
2. Listeden bir dosyaya tıklayınca sağda özellikleri görünür: boyut, tarih, biçim, CRC-32, MD5, SHA-256 ve ilk baytlar.
   - ELF: mimari, bayt sırası, giriş adresi
   - Intel HEX: adres aralığı, satır sağlaması (checksum) kontrolü
   - U-Boot uImage: yükleme ve giriş adresleri, başlık CRC'si
3. Cihazın IP adresini ve oturum bilgilerini girin, **Cihaza yükle**ye basın. Listedeki tüm dosyalar sırayla yüklenir.

## Bilinmesi gerekenler

- Cihazda aynı adlı dosya varsa **üzerine yazılır**.
- Yükleme iptal edilir veya hata alırsa yarım kalan dosya cihazdan silinmeye çalışılır; sonuç günlükte görünür.
- Yükleme sonunda dosya boyutu cihazdan sorularak doğrulanır (cihaz `SIZE` komutunu destekliyorsa). İçerik karşılaştırılmaz.
- FTP şifresizdir; parola ağda açık gider. Yalnızca güvendiğiniz ağlarda kullanın.
- Bağlantı ayarları hatırlanır, parola kaydedilmez.
- "Veri bağlantısı kurulamadı" hatasında **Pasif mod** seçeneğini değiştirip yeniden deneyin.

## Kod yapısı

| Sınıf | Görevi |
| --- | --- |
| `Launcher`, `UploaderApp` | Uygulamayı başlatır |
| `MainView` | Ekran ve kullanıcı işlemleri |
| `BinaryInspector`, `BinaryInfo` | Dosya özelliklerini çıkarır |
| `FtpUploader`, `FtpSettings` | FTP bağlantısı ve yükleme |
