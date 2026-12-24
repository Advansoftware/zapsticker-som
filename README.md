# ZapSticker Som v3.0.1 — App Android 100% Offline

Aplicativo **Android 100% local e offline** (sem servidor externo, sem cloud e **sem permissão de internet**) para transformar vídeos da galeria (ou gravados na hora) em **figurinhas animadas oficiais com áudio embutido (`.webp` + `.m4a`)** e enviá-las/atualizá-las direto na aba de figurinhas do WhatsApp!

## Baixar o APK (GitHub Releases)

- **[Baixar ZapSticker Som v3.0.1 (GitHub Releases)](https://github.com/Advansoftware/zapsticker-som/releases/latest)**
- **Download direto:** [`releases/ZapStickerSom-v3.0.1.apk`](https://github.com/Advansoftware/zapsticker-som/raw/v3.0.1/releases/ZapStickerSom-v3.0.1.apk) (**378 KB**, assinado v2+v3)

## Novidades da v3.0.1

- **Atualização no mesmo pack (sem duplicar no WhatsApp):**
  - Removida a rotação automática de `identifier` que na `v3.0.0` fazia o WhatsApp criar um segundo pack com o mesmo nome.
  - Agora cada pack mantém seu identificador **permanente** e atualiza no lugar via incremento de `image_data_version`, notificação completa do `StickerContentProvider` e abertura direta da atualização no WhatsApp.
  - Se a figurinha nova não aparecer imediatamente na bandeja do WhatsApp por cache visual, basta tocar em **Gerenciar** na aba de figurinhas e voltar.
- **Feedback claro em Meus Packs:**
  - Novo aviso de status direto em **Meus Packs** ao tocar em **Atualizar no WhatsApp**.
  - Compatível com a instalação anterior (`v3.0.0` / `v2.0.0`) usando a mesma chave de assinatura — suas figurinhas salvas são preservadas.

## Base v3.0.0 (100% offline no celular)

- Permissão `android.permission.INTERNET` removida do `AndroidManifest.xml` — funciona até em Modo Avião!
- [`AnimatedWebpMuxer.java`](android/app/src/com/advansoftware/zapstickersom/AnimatedWebpMuxer.java): muxer RFC 9649 puro em Java (`VP8X` + `ANIM` + `ANMF`), gerando figurinhas animadas `512×512` `<= 500 KB` com transparência real.
- [`M4aMuxer.java`](android/app/src/com/advansoftware/zapstickersom/M4aMuxer.java) + [`LocalAudioProcessor.java`](android/app/src/com/advansoftware/zapstickersom/LocalAudioProcessor.java): decodificação/codificação AAC-LC via `MediaExtractor`/`MediaCodec` com DSP em Java (velocidade, *Esquilo*, *Grave*, *Estourado*, normalização e fade) gerando `.m4a` **sem *edit list* (`edts`)**, aprovado pelo validador oficial do WhatsApp.
- [`LocalStickerEngine.java`](android/app/src/com/advansoftware/zapstickersom/LocalStickerEngine.java): extração de quadros, recorte/zoom/pinça/formas/legendas via `Canvas`, *filmstrip* JPEG de 8 quadros e loop adaptativo para caber sempre em `< 500 KB`.
- Vídeo de exemplo embutido (`demo_sample.mp4`) para testar mesmo sem internet.

## Como compilar o APK

Requer JDK 21 e Android SDK (`build-tools/35.0.0` + `platforms/android-35`):

```bash
bash android/build-apk.sh
```

O APK assinado é gerado em `dist/ZapStickerSom-v3.0.1.apk`.
