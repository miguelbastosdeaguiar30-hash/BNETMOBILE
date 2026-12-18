# BNET Android 🐆📱

*Compartilhar é inevitável.*

App Android da BNET com **compartilhamento de tela no celular** — coisa que o
navegador do celular não deixa fazer, mas o app deixa.

## Como funciona (resumo honesto)

- O app abre o site oficial da BNET
  (`https://miguelbastosdeaguiar30-hash.github.io/BNET/`) dentro dele.
  Assim, toda melhoria que você publicar no site aparece no app sozinha,
  sem recompilar nada. Precisa de internet pra abrir.
- **Login com email e senha** funciona normal.
  **Login com Google pode ser recusado dentro de app** (o Google bloqueia
  login em WebView em muitos casos) — se acontecer, entra com email/senha.
  Isso só dá pra confirmar testando no aparelho.
- **Câmera e microfone**: o app pede as permissões do Android na primeira
  vez que você entrar num canal de voz/vídeo.
- **Compartilhar tela**: ao tocar em **Tela** no canal de voz, o Android
  mostra a janela do sistema pedindo permissão pra capturar a tela.
  Aceitando, sua tela vai pros amigos do grupo. É imagem a ~12 quadros por
  segundo (suficiente pra mostrar o celular, não é vídeo de jogo) e **sem
  o som do aparelho** — sua voz continua indo pelo microfone normal.
  Pra parar: botão **Parar tela** no canal de voz.

## Passo a passo pra gerar o APK (igual ao do .exe)

1. Cria um repositório novo no GitHub chamado **`BNETandroid`** (público).
2. Baixa o `bnet-android.zip`, **extrai tudo** e abre a pasta extraída.
3. No GitHub: **Add file → Upload files**.
4. Seleciona **tudo que está dentro da pasta** (Ctrl+A) e **arrasta** pra
   área de upload — arrastando, as pastas vão junto.
   ⚠️ A pasta **`.github`** é escondida: se ela não aparecer no seu PC,
   ativa **Exibir → Itens ocultos** no Explorador de Arquivos antes de
   selecionar. Sem ela, nada compila.
   ⚠️ Não arrasta a pasta `bnet-android` em si, só o conteúdo dela.
5. **Commit changes**.
6. Vai na aba **Actions**: a compilação começa sozinha (ou clica em
   **Compilar BNET Android (APK) → Run workflow**). Espera ficar
   verdinho ✅ (uns 3–6 minutos na primeira vez).
7. Vai em **Releases** e baixa o **`BNET-android.apk`** da release
   "BNET Android (mais recente)".

## Instalar no celular

1. Manda o APK pro celular (WhatsApp pra você mesmo, cabo, Drive…).
2. Toca no arquivo pra instalar. O Android vai avisar que é de
   **fonte desconhecida** — permite a instalação (é o seu próprio app,
   compilado no seu GitHub).
3. Abre a **BNET**, entra com sua conta e testa: grupo → canal 🔊 Voz →
   botão **Tela** → aceita a permissão do sistema.

## Atualizar depois

- **Mudou só o site/HTML?** Não precisa fazer nada — o app já mostra a
  versão nova.
- **Mudou o app** (ícone, permissões, captura de tela)? Sobe os arquivos
  novos no repositório que o Actions compila e publica o APK novo
  sozinho. A galera baixa e instala por cima.

## Problemas comuns

- **Actions não compilou nada**: quase sempre é a pasta `.github` que não
  subiu (passo 4). Confere se ela aparece na lista de arquivos do repo.
- **"App não instalado"**: desinstala a versão anterior e instala de novo.
- **Tela preta pros amigos**: alguns apps (banco, streaming) bloqueiam a
  captura de propósito — a tela deles fica preta pra quem assiste. Normal.
- **Login Google recusado**: usa email e senha no app (ver acima).
