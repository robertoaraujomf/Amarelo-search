# Amarelo Search

Gerenciador de arquivos Android com uma **árvore otimizada** que organiza o
armazenamento por tipo de conteúdo, sem copiar nem duplicar arquivos.

## Funcionalidades

- **Otimizar árvore de arquivos**: ao marcar a opção, o app ignora arquivos de
  sistema e exibe apenas:
  - **Imagens** — todas as fotos e imagens, sempre com miniatura;
  - **Vídeos** — todos os vídeos, com pré-visualização em miniatura;
  - **Documentos** — PDFs, textos, planilhas, apresentações, e-books etc.;
  - **Áudios** — músicas e gravações, com os áudios de apps de conversa
    separados em **Áudios › Conversas › \<app\>**;
  - **Outros conteúdos** — somente arquivos compactados, downloads e demais
    conteúdos criados/baixados pelo usuário. Formatos temporários, backups,
    bancos e dados internos de apps não aparecem.
- **Exibir como galeria**: reúne imagens, vídeos, áudios, documentos e outros
  arquivos do usuário em uma única tela, agrupada por **data de recebimento**
  (Hoje, Ontem, dd/mm/aaaa) e mostrando a **origem** (WhatsApp, Telegram,
  Downloads, Câmera, Bluetooth, pasta de origem…). Tem filtros por tipo e busca
  por nome ou origem, para encontrar rapidamente PDFs ou fotos recebidas sem
  navegar por `Android › media › com.whatsapp › WhatsApp › Media`.
- **Galeria em mosaico**: os arquivos aparecem em um mosaico moderno, com
  molduras arredondadas, degradês, sombras, brilho e miniaturas de tamanhos
  variados.
- **GIFs e figurinhas do WhatsApp**: o app reconhece GIFs salvos como vídeo
  (`.mp4` em *WhatsApp Animated Gifs* ou com prefixo `GIF-`) e figurinhas
  salvas como imagem (`.webp`/`.tgs` com prefixo `STK-` ou em pastas de
  figurinhas). Os botões **Selecionar gifs** (Vídeos), **Selecionar
  figurinhas** (Imagens) e **Selecionar gifs e figurinhas** (galeria) agem como
  filtros: mostram apenas os arquivos identificados e ocultam o restante.
- **Limpeza de mídia**: na pasta Imagens e na galeria, **Excluir arquivos
  webp** remove todos os `.webp` após confirmação. Na galeria, **Excluir
  arquivos .opus** faz o mesmo com os áudios `.opus`.
- **Gerenciador de arquivos padrão**: ao desmarcar *Exibir como galeria*, o app
  pergunta se deseja ser o gerenciador de arquivos padrão e abre a tela de
  configurações do Android (a opção não existe em todas as versões).
- **Visualizador interno**: fotos com zoom, vídeos, áudios, PDFs e textos são
  abertos dentro do app, com navegação para o arquivo anterior/próximo.
  Formatos do Office e outros tipos sem renderização nativa oferecem
  **Abrir com**.
- **Compartilhamento em massa**: selecione vários arquivos e compartilhe todos
  de uma vez pelo WhatsApp, e-mail etc., inclusive tipos misturados.
- A árvore otimizada mostra apenas conteúdo criado ou baixado pelo usuário.
  Arquivos de persistência, configuração, cache, backup e criptografia de apps
  (por exemplo, bancos `msgstore.db.crypt*` do WhatsApp, preferências, chaves e
  logs) são ocultados dela, mas continuam visíveis e intactos na árvore real.
- Cada arquivo mostra de qual pasta do armazenamento original ele veio.
- Toda listagem de arquivos e pastas fica em **ordem alfabética** (A–Z).
- Na pasta **Imagens**, o botão **Selecionar imagens que não são fotos** analisa
  o conteúdo no próprio aparelho e, como filtro, deixa visíveis apenas capturas
  de tela, memes, figurinhas, documentos digitalizados, gráficos, logos e
  imagens semelhantes.
- Ainda na pasta **Imagens**, o botão **Excluir arquivos webp** apaga
  definitivamente todos os arquivos `.webp` do armazenamento original (e das
  duas árvores), após uma confirmação com quantidade e tamanho total.
- **Mover** na árvore otimizada altera apenas a organização virtual; o arquivo
  continua no mesmo lugar no disco.
- É possível criar **pastas virtuais** para organizar referências.
- **Renomear** e **excluir** sempre atuam no arquivo real e refletem nas duas
  árvores.
- A árvore otimizada guarda somente metadados (SQLite): nenhum arquivo é
  copiado.

## Permissão

O app precisa de acesso a todos os arquivos (`MANAGE_EXTERNAL_STORAGE`) para
gerenciar o armazenamento. Ao abrir, toque em **Conceder acesso aos arquivos** e
habilite a permissão nas configurações do Android.

## Build

Requisitos: JDK 17 e Android SDK 34.

```bash
./gradlew assembleDebug    # APK de desenvolvimento
./gradlew assembleRelease  # APK de release (assinado com a chave de debug)
```

Os APKs ficam em `app/build/outputs/apk/`. A versão pronta para instalar é
copiada para `dist/AmareloSearch-1.5.0.apk` e anexada à tag `v1.5.0`.

## Estrutura

- `FileRepository` — varredura do armazenamento e operações reais
  (renomear/mover/excluir).
- `VirtualTree` — monta a árvore otimizada a partir do índice e dos metadados.
- `Gallery` / `GalleryAdapter` — galeria unificada por data de recebimento e
  origem, com filtros por tipo.
- `ViewerActivity` — visualizador de fotos, vídeos, áudios, PDFs e textos.
- `ContentFilter` — decide o que é conteúdo do usuário e o que é estado de
  sistema/apps.
- `VirtualStore` — SQLite com pastas virtuais e reposicionamentos.
- `MainActivity` — navegação, permissões, seleção, compartilhamento e diálogos.
