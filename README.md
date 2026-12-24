# ZapSticker Som v3.0.0 — App Android 100% Offline

Aplicativo **Android 100% local e offline** (sem servidor externo, sem cloud e **sem permissão de internet**) para transformar vídeos da galeria (ou gravados na hora) em **figurinhas animadas oficiais com áudio embutido (`.webp` + `.m4a`)** e enviá-las/atualizá-las direto na aba de figurinhas do WhatsApp!

## Baixar o APK (GitHub Releases)

- **[Baixar ZapSticker Som v3.0.0 (GitHub Releases)](https://github.com/Advansoftware/zapsticker-som/releases/latest)**
- **Download direto:** [`releases/ZapStickerSom-v3.0.0.apk`](https://github.com/Advansoftware/zapsticker-som/raw/v3.0.0/releases/ZapStickerSom-v3.0.0.apk) (**378 KB**, assinado v2+v3)

## Novidades da v3.0.0

- **100% processado no celular (zero cloud):**
  - Permissão `android.permission.INTERNET` removida do `AndroidManifest.xml` — funciona até em Modo Avião!
  - [`AnimatedWebpMuxer.java`](android/app/src/com/advansoftware/zapstickersom/AnimatedWebpMuxer.java): muxer RFC 9649 puro em Java (`VP8X` + `ANIM` + `ANMF`), gerando figurinhas animadas `512×512` `<= 500 KB` com transparência real.
  - [`M4aMuxer.java`](android/app/src/com/advansoftware/zapstickersom/M4aMuxer.java) + [`LocalAudioProcessor.java`](android/app/src/com/advansoftware/zapstickersom/LocalAudioProcessor.java): decodificação/codificação AAC-LC via `MediaExtractor`/`MediaCodec` com DSP em Java (velocidade, *Esquilo*, *Grave*, *Estourado*, normalização e fade) gerando `.m4a` **sem *edit list* (`edts`)**, aprovado pelo validador oficial do WhatsApp.
  - [`LocalStickerEngine.java`](android/app/src/com/advansoftware/zapstickersom/LocalStickerEngine.java): extração de quadros, recorte/zoom/pinça/formas/legendas via `Canvas`, *filmstrip* JPEG de 8 quadros e loop adaptativo para caber sempre em `< 500 KB`.
  - Vídeo de exemplo embutido (`demo_sample.mp4`) para testar mesmo sem internet.
- **Atualização imediata de packs no WhatsApp:**
  - Desde o WhatsApp `2.25.9.78+`, packs já importados ficam em cache permanente no WhatsApp (`avoid_cache` foi descontinuado).
  - Agora o `StickerStore` rotaciona automaticamente o identificador interno do pack (`<dirName>_r<revision>`) sem copiar arquivos nem perder suas figurinhas salvas — assim cada nova figurinha abre imediatamente o diálogo de atualização do WhatsApp!
  - Em **Meus Packs**, cada pack adicionado exibe o botão **Atualizar no WhatsApp** (além de **Abrir**).

## Como compilar o APK

Requer JDK 21 e Android SDK (`build-tools/35.0.0` + `platforms/android-35`):

```bash
bash android/build-apk.sh
```

O APK assinado é gerado em `dist/ZapStickerSom-v3.0.0.apk`.
