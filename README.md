# ZapSticker Som v3.2.0 — App Android (Processamento Offline + Auto-Atualização)

Aplicativo **Android** com **processamento 100% local e offline** (sem servidor externo e sem cloud) para transformar vídeos da galeria, câmera ou **compartilhados direto do TikTok / Reels / WhatsApp** em **figurinhas animadas oficiais com áudio embutido (`.webp` + `.m4a`)**, enviá-las/atualizá-las direto no WhatsApp e **buscar atualizações sozinho pelo GitHub Releases**.

## Baixar o APK (GitHub Releases)

- **[Baixar ZapSticker Som v3.2.0 (GitHub Releases)](https://github.com/Advansoftware/zapsticker-som/releases/latest)**
- **Download direto:** [`releases/ZapStickerSom-v3.2.0.apk`](https://github.com/Advansoftware/zapsticker-som/raw/v3.2.0/releases/ZapStickerSom-v3.2.0.apk) (**398 KB**, assinado v2+v3)
- **Manifesto de atualização:** [`releases/latest.json`](https://raw.githubusercontent.com/Advansoftware/zapsticker-som/v3.2.0/releases/latest.json)

## Novidades da v3.2.0

- **Atualização automática a partir do GitHub:**
  - [`GithubUpdater.java`](android/app/src/com/advansoftware/zapstickersom/GithubUpdater.java): verifica automaticamente novos lançamentos em `Advansoftware/zapsticker-som` ao abrir o app (a cada 2h, com opção de ligar/desligar no diálogo), faz *fallback* via redirecionamento `/releases/latest` + `releases/latest.json` caso a API do GitHub limite taxa (CGNAT), baixa apenas de hosts HTTPS permitidos do GitHub e valida integridade **SHA-256** + `PackageArchiveInfo` antes de instalar.
  - [`ApkUpdateProvider.java`](android/app/src/com/advansoftware/zapstickersom/ApkUpdateProvider.java): `ContentProvider` puro (zero AndroidX) somente leitura para abrir o instalador nativo do Android com segurança e sem perder seus packs salvos.
  - Botão discreto no cabeçalho para checar manualmente a qualquer momento, banner não-bloqueante na tela inicial e modal com novidades, barra de progresso e guia de permissão **"Permitir desta fonte"**.
- **Processamento de mídia continua 100% offline:** as permissões `INTERNET` e `REQUEST_INSTALL_PACKAGES` existem exclusivamente para o atualizador do GitHub (`LocalStickerEngine`, `LocalAudioProcessor`, `AnimatedWebpMuxer`, `M4aMuxer` e `app.js` têm zero chamadas de rede).

## Recursos da v3.1 / v3.0

- **Compartilhar vídeo direto do TikTok / Instagram / Galeria para o app** (`ACTION_SEND`, `ACTION_SEND_MULTIPLE` e `ACTION_VIEW` `video/*`).
- **Reprodutor e recorte (`Início` / `Fim`) 100% fluidos e sem travar em 1 segundo** (streaming `Range` corrigido, fila de *seek* em 60fps, play/pause por toque, **↺ Do início** e ajuste fino **`−0,1s` / `+0,1s`**).
- **Atualização no mesmo pack (sem duplicar no WhatsApp)** via incremento de `image_data_version`.
- Muxer RFC 9649 WebP puro em Java ([`AnimatedWebpMuxer.java`](android/app/src/com/advansoftware/zapstickersom/AnimatedWebpMuxer.java)) + M4A AAC-LC sem *edit list* ([`M4aMuxer.java`](android/app/src/com/advansoftware/zapstickersom/M4aMuxer.java) + [`LocalAudioProcessor.java`](android/app/src/com/advansoftware/zapstickersom/LocalAudioProcessor.java)) + [`LocalStickerEngine.java`](android/app/src/com/advansoftware/zapstickersom/LocalStickerEngine.java).
- Vídeo de exemplo embutido (`demo_sample.mp4`) para testar mesmo sem internet.

## Como compilar o APK

Requer JDK 21 e Android SDK (`build-tools/35.0.0` + `platforms/android-35`):

```bash
bash android/build-apk.sh
```

O APK assinado é gerado em `dist/ZapStickerSom-v3.2.0.apk`.
