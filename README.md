# ZapSticker Som — Criador Mobile-First de Figurinhas com Áudio para WhatsApp

Aplicação web **mobile-first** com interface limpa e intuitiva (modo `Cortar no quadrado` / `Mostrar inteira` com fundo transparente quadriculado, ajuste por arraste e pinça com dois dedos, slider de `Zoom`, `Velocidade` `1x / 1,1x / 1,2x / 1,3x`, prévia `Ver o trecho` e barra verde interativa de corte até 10 segundos) para criar **figurinhas animadas com áudio integrado** para o WhatsApp:

- **Figurinha única com áudio (`figurinha-com-som.mp4` 512×512 H.264 + AAC `-use_editlist 0`)**: pronta para adicionar no WhatsApp pelo fluxo nativo **Figurinhas → `+ Criar` → Som original** e para compartilhar diretamente em um único arquivo (evitando o erro de mensagem vazia ao enviar múltiplos formatos separados).
- **Figurinha animada oficial (`figurinha.webp` 512×512 < 500 KB)** com otimizador multi-pass automático + **som oficial (`som.opus` *gapless*, mono 32 kbps, ≤ 256 KB)** usando `aresample=48000:async=1:first_pts=0`.
- **Pacotes `.wastickers` e `.zip` no padrão 2026**: incluem `tray.png` (`96×96`), `.webp`, `.opus` e `contents.json` com o campo `sound_file` (e pasta `prontas-para-whatsapp/` com os `.mp4` no `.zip`).
- **Extras opcionais**: legenda na figurinha, efeitos de voz (*Original*, *Esquilo*, *Grave*, *Estourado*), gravação de voz pelo microfone ou troca de áudio.

## Como adicionar no WhatsApp

1. Escolha um vídeo da galeria, ajuste o quadrado/trecho e toque em **Usar esse trecho**.
2. Toque na figurinha pronta para ver e ouvir imagem + áudio juntos.
3. Toque em **1. Baixar figurinha c/ som no celular** (ou **Compartilhar direto pro WhatsApp**).
4. No WhatsApp, abra uma conversa → **Figurinhas** → **`+ Criar`** → escolha o clipe salvo com **Som original** ativo e envie (depois toque na figurinha e em **Favoritar**).

## Como executar localmente

```bash
npm install
npm start
```

O servidor iniciará em `http://localhost:8080`.
