# ZapSticker Som — Criador Mobile-First de Figurinhas com Áudio para WhatsApp

Aplicação web **mobile-first** para subir vídeos do celular, cortar o trecho exato, enquadrar no formato quadrado oficial do WhatsApp (**512×512 px**), adicionar legendas estilo meme, aplicar efeitos de voz/dublagem e gerar:

- **Figurinha animada oficial (`.webp` 512×512)** com otimizador multi-pass automático que garante peso sempre **abaixo de 500 KB** e duração dentro do limite oficial do WhatsApp;
- **Nota de voz nativa do WhatsApp (`.ogg` Opus 48 kHz mono VoIP)** sincronizada com a figurinha + onda sonora real de 36 barras;
- **Áudio universal (`.mp3`)** e **Vídeo quadrado com som embutido (`.mp4` 512×512)**;
- **Exportador de pacotes `.wastickers`** (com ícone `96×96` `tray.png` para *Sticker Maker*) e **Kit Completo `.zip`**.

## Como executar localmente

```bash
npm install
npm start
```

O servidor iniciará em `http://localhost:8080`.
