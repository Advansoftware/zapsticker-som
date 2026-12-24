# ZapSticker Som — Figurinhas Animadas com Áudio para WhatsApp (Web + App Android Nativo)

Estúdio **mobile-first** com interface intuitiva (ajuste por arraste e pinça, `Cortar no quadrado` / `Mostrar inteira`, `Velocidade` `1x–1,3x`, barra verde interativa de corte até **9,5s**, progresso real de **0% a 100%** em 4 etapas e retomada automática ao voltar para a aba) + **App Android nativo (`ZapStickerSom.apk`)** que implementa o `StickerContentProvider` oficial do WhatsApp (dez/2026) com suporte à coluna `sticker_sound_file_name` (`.opus`) para adicionar figurinhas animadas com som **em 1 toque direto na aba de figurinhas do WhatsApp**!

## Por que existe o App Android (`ZapStickerSom.apk`)?

Navegadores (Chrome/Safari) não têm permissão no Android para injetar pacotes na bandeja de figurinhas do WhatsApp — compartilhar um `.mp4` numa conversa faz o WhatsApp enviá-lo como vídeo comum (`0:10`). Nosso app leve (**141 KB**) usa a API oficial `com.whatsapp.intent.action.ENABLE_STICKER_PACK` + `StickerContentProvider` (`com.whatsapp.sticker.READ`) para entregar:

- **`.webp` animado `512×512` (≤ 500 KB)** com otimizador multi-pass automático e recorte sem travamento (`trim=start=0` + `-loop 1` + `shortest=1`);
- **`.opus` *gapless* mono 32 kbps (≤ 256 KB, ≤ 10.000 ms)** validado byte a byte (`OggS`, `OpusHead`, `oggOpusDurationMs`);
- **`contents.json`** oficial com `sound_file` (também disponível em `.wastickers` / `.zip`);
- **Preenchimento automático** com 2 figurinhas animadas leves (`bonus_1.webp` / `bonus_2.webp`) enquanto o pack tem menos de 3 figurinhas próprias (requisito mínimo do WhatsApp), removidas automaticamente assim que você cria 3 ou mais.

## Como instalar o App Android

Baixe diretamente no celular:
- **`https://zapsticker-som-669077701655.us-west2.run.app/download/zapsticker-som.apk`**

## Como compilar o APK do zero

O app Android em `android/` usa apenas APIs nativas do framework Android (sem dependências Gradle pesadas) e é compilado com `aapt2`, `javac`, `d8`, `zipalign` e `apksigner`:

```bash
bash android/build-apk.sh
```

O APK assinado é gerado em `public/download/zapsticker-som.apk`.

## Como rodar o servidor localmente

```bash
npm install
npm start
```

O servidor iniciará em `http://localhost:8080`.
