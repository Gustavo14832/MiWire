# MiWire 346 para Android TV

[Baixar o APK ARMv7](MiWire-346-ARMv7.apk?raw=true)

A versão 346 da linha GLES passa a usar o nome **MiWire** no menu da TV. Para atualizar a 346 anterior, abra o novo APK e aceite a atualização sem desinstalar. O código da versão continua em 346. O pacote é `com.miwire.teste.gles.pulsefree` e utiliza a assinatura de desenvolvimento da linha GLES. A chave não acompanha o repositório.

- SHA-256 do APK `ef470147bb49cf16b4ca20b295ab89c31a1accd7ff622348b9bc65279bce96b8`
- SHA-256 do certificado `88def7d46f85d76c2b911c8f8ad48e0eccc41f0b1cf9cad83b020c6895d65d8a`

## Mudanças acumuladas

O perfil Direct 1080p60 inclui recuperação da cadência, tratamento de recuos do relógio RTP, ajustes no áudio, no mouse e no teclado e melhorias na recepção de vídeo. A 346 copia quadros HEVC completos elegíveis diretamente para o buffer do decodificador síncrono e trata respostas nulas durante a conexão e a consulta ao decodificador. Veja o [histórico](../../CHANGELOG.md).

## Verificação local

A compilação no Windows passou. O novo APK tem o mesmo certificado, permissões, arquivos DEX e bibliotecas nativas da 346 anterior. O nome foi verificado nas 29 entradas de idioma e padrão retornadas pelo Android SDK. A instalação em dispositivo físico não foi testada nesta revisão.

Use `verify346.ps1 -Apk <arquivo.apk> -BuildTools <diretório-do-Android-Build-Tools>` no PowerShell para verificar nome, pacote, versão, arquitetura e assinatura.

## Fontes

Inicialize os submódulos recursivamente. No diretório `app/src/main/jni/moonlight-core/moonlight-common-c` da revisão `a7c918c4f0cdf6f4e9384a176afc947b8dd02dbf`, aplique uma vez o [patch de recepção](receive341.patch) com `git apply`. Use o NDK 29.0.14206865. Na raiz do projeto, o perfil desta edição é selecionado com o comando abaixo.

```powershell
.\gradlew.bat -PmiwireBoxLocal=true -I release/box-gles-vsync/candidate346.gradle :app:assembleNonRootRelease
```

A bancada usou bibliotecas ARMv7 pré-compiladas. Para fornecer as suas, acrescente `-PmiwireBoxLibs=<diretório que contém armeabi-v7a>`. A compilação limpa desde um clone novo não foi validada. Uma chave diferente impede a atualização sobre a edição instalada.
