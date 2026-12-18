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
- **Exibir como galeria (somente mídias)**: reúne apenas fotos, vídeos, GIFs
  e figurinhas recebidos ou baixados em uma única tela, agrupada por **data de
  recebimento** (Hoje, Ontem, dd/mm/aaaa) e mostrando a **origem** (WhatsApp,
  Telegram, Downloads, Câmera, Bluetooth, pasta de origem…). Documentos,
  áudios e outros arquivos continuam apenas na árvore otimizada. A galeria tem
  filtros por tipo (imagens e vídeos) e busca por nome ou origem.
- **Galeria em mosaico**: miniaturas quadradas e retangulares (verticais e
  horizontais) de tamanhos variados, com alguns cartões em destaque. O mosaico
  é justificado e preenche as colunas sem deixar espaços vazios internos. Os
  cartões não têm margem, cantos arredondados, contorno nem sombra entre si,
  formando um mosaico contínuo. A pré-visualização real de cada arquivo fica
  visível, sem camadas de brilho ou pulsação sobre a imagem. Ao selecionar um
  arquivo, o cartão não muda de tamanho, margem ou elevação, por isso nada se
  desloca.
- **Selecionar tudo / Selecionar todos**: a galeria tem a caixa **Selecionar
  tudo** para todos os arquivos exibidos e cada grupo de data tem **Selecionar
  todos**. O estado acompanha a seleção normal (toque longo) e o modo de ação.
- **Sincronização com o Google Fotos**: o app pode se conectar a uma conta
  Google do aparelho (escolhida no seletor do sistema). Para **cada mídia**, o
  app pesquisa se aquele arquivo exato (caminho, tamanho e data de modificação)
  já foi entregue ao Google Fotos nessa conta, por meio de um registro local
  por conta. Só nesse caso mostra o selo **Sincronizado**; quando não há essa
  confirmação, mostra **Não verificado** — nunca “Não sincronizado”. O botão
  **Sincronizar agora** envia todas as mídias não verificadas para o Google
  Fotos; se ainda não houver conta conectada, o app pede a conta e depois
  sincroniza. O Android não oferece uma API pública para consultar o estado
  interno de backup/upload do Google Fotos nem listar a biblioteca da conta,
  então o app não consulta a nuvem e explica essa limitação no próprio resumo
  da galeria. O app não tem permissão de internet.
- **Exclusão local**: excluir no Amarelo Search apaga apenas o arquivo do
  armazenamento do aparelho; fotos e vídeos já sincronizados continuam no
  Google Fotos, porque o app nunca apaga nada na conta Google. Os diálogos de
  exclusão avisam isso.
- **GIFs e figurinhas do WhatsApp**: o app reconhece GIFs salvos como vídeo
  (`.mp4` em *WhatsApp Animated Gifs* ou com prefixo `GIF-`) e figurinhas
  salvas como imagem (`.webp`/`.tgs` com prefixo `STK-` ou em pastas de
  figurinhas). Os botões **Selecionar gifs** (Vídeos), **Selecionar
  figurinhas** (Imagens) e **Selecionar gifs e figurinhas** (galeria) agem como
  filtros: mostram apenas os arquivos identificados e ocultam o restante.
- **Limpeza de mídia**: na pasta Imagens e na galeria, **Excluir arquivos
  webp** remove todos os `.webp` após confirmação. Na galeria, **Excluir
  arquivos .opus** faz o mesmo com os áudios `.opus`.
- **Provedor de documentos do Android**: o app aparece no seletor de arquivos
  do sistema (Abrir, Anexar arquivo, Escolher foto etc.) como uma fonte
  navegável, graças a um `DocumentsProvider` com acesso às pastas do
  armazenamento. O Android não permite que um app se imponha como único
  seletor; o usuário escolhe o Amarelo Search na lista de provedores ou define o
  padrão nas configurações do aparelho.
- **Gerenciador de arquivos padrão**: o diálogo só aparece quando o Android (ou
  o fabricante) realmente oferece o papel de gerenciador de arquivos padrão
  (`android.app.role.FILE_MANAGER`). Em versões como o Android 14 padrão, em que
  essa opção não existe, o app não pede nada. Quando o papel existe e o app
  ainda não é o padrão, ele pergunta ao abrir, com a caixa **Não perguntar
  novamente** para nunca mais exibir o aviso.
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
copiada para `dist/AmareloSearch-1.8.0.apk` e anexada à tag `v1.8.0`.

## Estrutura

- `FileRepository` — varredura do armazenamento e operações reais
  (renomear/mover/excluir).
- `VirtualTree` — monta a árvore otimizada a partir do índice e dos metadados.
- `Gallery` / `GalleryAdapter` / `MosaicLayoutManager` — galeria unificada por
  data de recebimento e origem, com filtros e mosaico justificado de miniaturas
  quadradas, verticais e horizontais.
- `AmareloDocumentsProvider` — provedor SAF que torna o app uma fonte navegável
  no seletor de arquivos do Android.
- `GooglePhotosSync` — conexão com a conta Google do aparelho, verificação de
  presença do Google Fotos e registro local, por conta, que confirma quais
  arquivos exatos já foram entregues ao Google Fotos (os demais ficam como
  “Não verificado”, nunca “Não sincronizado”).
- `ViewerActivity` — visualizador de fotos, vídeos, áudios, PDFs e textos.
- `ContentFilter` — decide o que é conteúdo do usuário e o que é estado de
  sistema/apps.
- `VirtualStore` — SQLite com pastas virtuais e reposicionamentos.
- `MainActivity` — navegação, permissões, seleção, compartilhamento e diálogos.
