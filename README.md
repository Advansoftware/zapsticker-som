# ZapSticker Som v2.0.0 — App Android (Figurinhas Animadas com Áudio para WhatsApp)

Aplicativo **100% focado no Android** para transformar vídeos da galeria (ou gravados na hora) em **figurinhas animadas oficiais com áudio embutido (`.webp` + `.opus`)** e adicioná-las em **1 toque direto na aba de figurinhas do WhatsApp**.

> A versão web foi encerrada: o WhatsApp só permite adicionar pacotes reais com som por meio de um app Android nativo usando o `StickerContentProvider` oficial (`com.whatsapp.intent.action.ENABLE_STICKER_PACK`). O backend Node.js/FFmpeg atua exclusivamente como API *headless* de processamento de mídia para o app.

## Baixar o APK (GitHub Releases)

Baixe a versão mais recente diretamente pelo celular na página de Releases:

- **[Baixar ZapSticker Som (GitHub Releases)](https://github.com/Advansoftware/zapsticker-som/releases/latest)**

## Principais recursos (v2.0.0)

- **Interface Android nativa renovada**: visual limpo e leve (alabastro + verde-esmeralda), ícone adaptativo, barra de navegação inferior (**Criar** e **Meus Packs**), suporte ao botão voltar do sistema e feedback tátil (*haptics*).
- **Prévia instantânea sem espera**: ao escolher o vídeo, o editor abre na hora com *filmstrip* real de 8 quadros na barra de corte enquanto o envio ocorre em segundo plano.
- **Editor completo por gestos**: enquadramento 1:1 com arraste + pinça com dois dedos, guia 3×3 durante o ajuste, modos *Cortar no quadrado* e *Mostrar inteira*, *Zoom* (`1x–3x`), *Velocidade* (`1x–1,3x`), corte preciso até **9,5 s**.
- **Personalização rápida**: legendas (*Meme* ou *Tarja amarela*), efeitos de voz (*Original*, *Esquilo*, *Grave*, *Estourado*), gravação de voz/áudio customizado e formatos de borda (*Suave*, *Quadrada*, *Moldura*, *Redonda*).
- **Processamento rápido em 4 etapas (0%–100%)**: sem codificação MP4 desnecessária, com validação automática de `.webp` animado (`512×512`, `<= 500 KB`, múltiplos quadros `ANMF`) e `.opus` *gapless* (`<= 256 KB`, `<= 10.000 ms`, `OggS`/`OpusHead`).
- **Meus Packs offline**: ouça figurinhas salvas mesmo sem internet, crie múltiplos packs, renomeie, remova figurinhas e reenvie packs ao WhatsApp quando quiser.

## Estrutura do projeto

- `android/` — Código-fonte Android em Java (`MainActivity`, `StickerContentProvider`, `StickerStore`, `WhitelistCheck`), recursos/ícones adaptativos e interface embutida em `android/app/assets/www/`.
- `server.js` — API *headless* Express + FFmpeg (`POST /api/upload`, `POST /api/jobs`, `GET /api/jobs/:jobId`, `GET /api/media/...`).

## Como compilar o APK

Requer JDK 21 e Android SDK (`build-tools/35.0.0` + `platforms/android-35`):

```bash
bash android/build-apk.sh
```

O APK assinado é gerado em `dist/ZapStickerSom-v2.0.0.apk`.

## Como rodar a API localmente

```bash
npm install
npm start
```
