<div align="center">

<img src="app/src/main/assets/icon.png" width="96" alt="">

# DashboardOnTV

**O estado da sua rede e do seu homelab na tela inicial da TV, ao lado do HDMI, da antena e dos seus apps.**

[![Testes](https://github.com/samueldedios/DashboardOnTV/actions/workflows/pruebas.yml/badge.svg?branch=develop)](https://github.com/samueldedios/DashboardOnTV/actions/workflows/pruebas.yml)
[![Versão](https://img.shields.io/github/v/release/samueldedios/DashboardOnTV?include_prereleases&label=vers%C3%A3o)](https://github.com/samueldedios/DashboardOnTV/releases)
[![Licença: GPL-3.0](https://img.shields.io/badge/licen%C3%A7a-GPL--3.0-blue)](LICENSE)
![Android 6 ou posterior](https://img.shields.io/badge/Android-6%20ou%20posterior-3ddc84)

[Español](README.md) · [English](README.en.md) · **Português**

[Baixar](#baixar) · [Primeiros passos](#primeiros-passos) · [Como funciona](#como-funciona) · [Documentação](#documentação) · [Contribuir](#contribuir)

</div>

![Tela inicial com dados de exemplo](docs/img/inicio.png)

DashboardOnTV é uma tela inicial (*launcher*) livre para Google TV, Android TV e TV box. Ao ligar a TV, você vê as suas câmeras e se algo caiu e, na mesma tela, muda para o HDMI ou abre o YouTube. Não depende da nuvem nem envia estatísticas; só consulta o GitHub para procurar atualizações.

> [!WARNING]
> **Em desenvolvimento.** Foi testado com testes automáticos, emuladores de Android TV e equipamentos simulados, mas ainda não em uma TV real. Mantenha o launcher original para poder [voltar atrás](docs/instalar.md#volver-atrás).

## O que faz

- **Mostra quatro câmeras** na primeira tela, e qualquer uma em tela cheia.
- **Avisa o que caiu:** os equipamentos sem resposta vêm primeiro, em vermelho e com o tempo que estão assim.
- **Resume a sua rede:** tráfego de Internet da última hora, servidores, DNS, NAS e contêineres, com os detalhes de cada equipamento.
- **Mantém a TV como TV:** entradas HDMI, antena e apps na mesma tela.
- **Funciona pelo celular:** um código QR abre um controle remoto no navegador, sem instalar nada.
- **Protege a configuração:** a família usa o controle; mudar algo exige a senha do administrador.
- **Orienta a instalação:** um assistente pede permissões, servidor e senha, e termina no celular.
- **Atualiza sozinho** com as versões publicadas aqui.
- **Fala espanhol, inglês e português.**

<p align="center">
  <img src="docs/img/control.png" width="260" alt="Controle remoto no celular">
</p>

### Falta comprovar

- TVs TCL e TV box reais.
- Gravadores e câmeras reais. O vídeo foi testado com câmeras simuladas em Android TV 11 e 14 emulados.

## Baixar

**[Ir para os downloads](https://github.com/samueldedios/DashboardOnTV/releases)** e escolher o arquivo `.apk` da versão mais recente. Se a página estiver vazia, a primeira versão ainda não foi publicada; enquanto isso, você pode [compilá-la](docs/desarrollo.md).

| Versão | Exemplo | Para quem |
| --- | --- | --- |
| Estável | `0.7.104` | Uso diário. Vem do branch `main` |
| De desenvolvimento | `0.7.103-dev` | Testar o mais recente. Vem do branch `develop` |

## Primeiros passos

Você precisa de um equipamento com Android 6 ou posterior e de um PC com [ADB](https://developer.android.com/tools/adb) na mesma rede.

1. Ative a depuração na TV e instale o app:

   ```shell
   adb connect IP_DA_TV:5555
   adb install -r dashboardontv-VERSAO.apk
   ```

2. Abra o app e siga o assistente. Sem configurar nada, ele mostra dados de exemplo.
3. Escaneie o código QR e termine a configuração no celular.
4. Para usá-lo como tela inicial, siga o [guia de instalação](docs/instalar.md) (em espanhol). Ele também explica as permissões e como voltar atrás.

Ainda não tem um servidor? O [guia do servidor](homeassistant/README.md) (em espanhol) instala o Home Assistant com Docker.

## Como funciona

Um servidor da sua rede vigia os equipamentos e a TV só mostra o resultado. Assim a TV trabalha pouco e as senhas dos equipamentos ficam no servidor.

```mermaid
flowchart LR
    subgraph red["Equipamentos da sua rede"]
        direction TB
        E1["MikroTik, AdGuard Home, Proxmox,<br/>NAS, Docker, qBittorrent"]
        E2["Gravador e câmeras"]
    end
    subgraph servidor["Servidor com Docker"]
        direction TB
        HA["Home Assistant<br/>ou Homepage"]
        GO["go2rtc<br/>une 4 câmeras"]
    end
    subgraph tv["TV"]
        APP["DashboardOnTV"]
    end
    CEL["Celular ou PC"]

    E1 --> HA
    E2 --> HA
    E2 --> GO
    HA -->|"estados"| APP
    GO -->|"um único vídeo"| APP
    CEL -->|"controle e<br/>configuração"| APP
```

As conexões com o servidor só ficam abertas enquanto o painel está na tela:

```mermaid
sequenceDiagram
    actor U as Pessoa
    participant TV as DashboardOnTV
    participant HA as Home Assistant
    U->>TV: Liga a TV ou pressiona Início
    TV->>HA: Conecta com um token
    HA-->>TV: Estado de todos os equipamentos
    loop Enquanto o painel está na tela
        HA-->>TV: Avisa cada mudança
    end
    U->>TV: Abre o YouTube ou o HDMI
    TV->>HA: Fecha a conexão
```

Se o servidor parar de responder, os últimos dados ficam em cinza com o horário. O HDMI e os apps continuam funcionando.

Cada mudança aprovada chega sozinha às TVs:

```mermaid
flowchart LR
    C["Mudança em<br/>develop ou main"] --> P["Testes<br/>automáticos"]
    P -->|"passam"| F["Versão assinada<br/>em Releases"]
    F --> A["A TV avisa<br/>e se atualiza"]
    P -->|"falham"| X["Não é publicada"]
```

## Tecnologias

| Parte | Feita com |
| --- | --- |
| App | [Kotlin](https://kotlinlang.org/) e views nativas do Android |
| Dados | [Home Assistant](https://www.home-assistant.io/) por WebSocket ([Java-WebSocket](https://github.com/TooTallNate/Java-WebSocket)), [Homepage](https://gethomepage.dev/) por HTTP |
| Vídeo das câmeras | [AndroidX Media3](https://github.com/androidx/media) na TV; [go2rtc](https://github.com/AlexxIT/go2rtc) e [FFmpeg](https://ffmpeg.org/) no servidor |
| Servidor | [Docker Compose](https://docs.docker.com/compose/) |
| Controle no celular | HTML, CSS e JavaScript sem dependências; protocolo Android TV Remote; [QR da Nayuki](https://www.nayuki.io/page/qr-code-generator-library) |
| Testes | [JUnit](https://junit.org/), [Robolectric](https://robolectric.org/) e emuladores de Android TV |
| Publicação | [Gradle](https://gradle.org/) e [GitHub Actions](https://docs.github.com/actions) |

## Documentação

Os guias estão em espanhol. Traduções são bem-vindas.

| Guia | Conteúdo |
| --- | --- |
| [Instalar e atualizar](docs/instalar.md) | ADB, permissões, assistente, atualizações e como voltar atrás |
| [Servidor](homeassistant/README.md) | Home Assistant com Docker, equipamentos e câmeras |
| [Configurar o painel](docs/configurar.md) | Home Assistant, Homepage, consulta direta e câmeras |
| [Controle remoto](docs/control-remoto.md) | QR, o que cada pessoa pode fazer e como ligar a TV |
| [Desenvolvimento](docs/desarrollo.md) | Compilar, testar e publicar |

## Contribuir

Contribuições são bem-vindas em espanhol, inglês ou português.

1. Descreva sua ideia ou o erro em uma [issue](https://github.com/samueldedios/DashboardOnTV/issues). Se for um erro, informe o modelo da TV, a versão do Android e a do app.
2. Crie seu branch a partir de `develop` e envie o pull request para `develop`. `main` só recebe versões estáveis.
3. Antes de enviar, execute `./gradlew assembleDebug testDebugUnitTest`. Você não precisa ter os equipamentos: o app traz dados de exemplo e os testes os simulam.

Não inclua endereços, senhas nem capturas de uma rede real.

## Segurança

A página web da TV usa HTTP e foi pensada só para a rede local. Não exponha à Internet a porta dela nem as do servidor. Use em cada equipamento um usuário somente leitura.

## Licença e créditos

Copyright (C) 2026 samueldedios. Software livre sob a [GPL, versão 3](LICENSE), sem garantia.

O painel é inspirado no [Homepage](https://github.com/gethomepage/homepage). As bibliotecas, fontes e projetos de referência, com suas licenças, estão em [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). As marcas mencionadas pertencem aos seus donos; este projeto não é afiliado a elas.
