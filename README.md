# ZapSticker Som v3.1.0 — App Android 100% Offline

Aplicativo **Android 100% local e offline** (sem servidor externo, sem cloud e **sem permissão de internet**) para transformar vídeos da galeria, câmera ou **compartilhados direto do TikTok / Reels / WhatsApp** em **figurinhas animadas oficiais com áudio embutido (`.webp` + `.m4a`)** e enviá-las/atualizá-las direto na aba de figurinhas do WhatsApp!

## Baixar o APK (GitHub Releases)

- **[Baixar ZapSticker Som v3.1.0 (GitHub Releases)](https://github.com/Advansoftware/zapsticker-som/releases/latest)**
- **Download direto:** [`releases/ZapStickerSom-v3.1.0.apk`](https://github.com/Advansoftware/zapsticker-som/raw/v3.1.0/releases/ZapStickerSom-v3.1.0.apk) (**382 KB**, assinado v2+v3)

## Novidades da v3.1.0

- **Compartilhar vídeo direto do TikTok / Instagram / Galeria para o app:**
  - Registrados `ACTION_SEND`, `ACTION_SEND_MULTIPLE` e `ACTION_VIEW` (`video/*`) com `singleTask` + `onNewIntent`. Ao tocar em **Compartilhar → Salvar vídeo (Baixar) → Outros / ZapSticker Som** no TikTok (ou compartilhar qualquer vídeo da Galeria/Arquivos/WhatsApp), o vídeo abre direto na tela de recorte!
- **Reprodutor e recorte (`Início` / `Fim`) 100% fluidos e sem travar em 1 segundo:**
  - Corrigido o bug do `AndroidStreamReaderURLLoader` no WebView Android (`crbug.com/40739128`), eliminando o `skip` duplo e o cabeçalho `Content-Length` duplicado que faziam o vídeo travar após ~1s.
  - Removido o loop infinito de *seek* em *keyframes* no `timeupdate`, adicionada fila de *seek* não bloqueante em 60fps, **toque direto no vídeo para Pausar/Reproduzir**, botão **↺ Do início**, pré-visualização ao vivo do quadro exato tanto ao arrastar o **Início** quanto o **Fim**, e ajuste fino de **`−0,1s` / `+0,1s`** para cortar na sílaba exata.
- **Atualização no mesmo pack (sem duplicar no WhatsApp):**
  - Mantém o `identifier` do pack permanente e atualiza no lugar via incremento de `image_data_version`.

## Base v3.0 (100% offline no celular)

- Permissão `android.permission.INTERNET` removida do `AndroidManifest.xml` — funciona até em Modo Avião!
- [`AnimatedWebpMuxer.java`](android/app/src/com/advansoftware/zapstickersom/AnimatedWebpMuxer.java): muxer RFC 9649 puro em Java (`VP8X` + `ANIM` + `ANMF`), gerando figurinhas animadas `512×512` `<= 500 KB` com transparência real.
- [`M4aMuxer.java`](android/app/src/com/advansoftware/zapstickersom/M4aMuxer.java) + [`LocalAudioProcessor.java`](android/app/src/com/advansoftware/zapstickersom/LocalAudioProcessor.java): decodificação/codificação AAC-LC via `MediaExtractor`/`MediaCodec` com DSP em Java (velocidade, *Esquilo*, *Grave*, *Estourado*, normalização e fade) gerando `.m4a` **sem *edit list* (`edts`)**, aprovado pelo validador oficial do WhatsApp.
- [`LocalStickerEngine.java`](android/app/src/com/advansoftware/zapstickersom/LocalStickerEngine.java): extração de quadros, recorte/zoom/pinça/formas/legendas via `Canvas`, *filmstrip* JPEG de 10 quadros e loop adaptativo para caber sempre em `< 500 KB`.
- Vídeo de exemplo embutido (`demo_sample.mp4`) para testar mesmo sem internet.

## Como compilar o APK

Requer JDK 21 e Android SDK (`build-tools/35.0.0` + `platforms/android-35`):

```bash
bash android/build-apk.sh
```

O APK assinado é gerado em `dist/ZapStickerSom-v3.1.0.apk`.
