# MiWire Box GLES 341 para Xiaomi TV Box S de 3ª geração

Atualização da edição ARMv7 340. O perfil Direct 1920 × 1080 a 60 FPS com ritmo Mi Box passa a iniciar com recuperação a 60 Hz. A reserva adaptativa continua desligada. O menu permite desativar a recuperação até a próxima conexão.

## Recepção

A referência foi [Artemis experimental.9](https://github.com/ClassicOldSong/moonlight-android/releases/tag/v20.3.0-experimental.9), de ClassicOldSong, e a leitura unitária do seu [núcleo](https://github.com/ClassicOldSong/moonlight-common-c/blob/c999436858471dfefa7617af3b7dc03ec1644ce4/src/VideoStream.c). A adaptação é própria do MiWire. O primeiro pedido pede um datagrama. Quando uma leitura de até 16 devolve só um pacote e não há blocos pendentes nem montados à espera, a próxima leitura volta a pedir um. Depois dela o receptor retoma o limite de 16. Cada leitura pode retornar assim que chega um pacote. As estruturas são reutilizadas e os buffers entregues à fila RTP são repostos antes de novo uso.

A 341 mantém a separação entre recepção e decoder. Preserva a saída HEVC direta, o agendamento de apresentação da 340, as prioridades, o mouse relativo, o bitrate e a configuração de áudio. Não ativa descarte de quadros para perseguir a média de FPS.

## Como ler os picos

O maior intervalo na entrada seleciona o par de quadros com maior intervalo no app naquela janela. Origem é o intervalo dos timestamps RTP. O instante de envio real do Apollo não é medido. O primeiro pacote é marcado no processamento RTP após a leitura do socket.

A linha **Mesmo quadro** acompanha o segundo quadro do par. A primeira duração inclui o restante da recepção e montagem. A segunda inclui a fila do decoder e a passagem para o app, antes da decodificação. O CSV acrescenta `assembly_duration_us` e `handoff_duration_us` no relógio nativo. Valores ausentes ficam em branco. Não subtraia diretamente `submit_ns` de `assembled_us`, pois os relógios têm origens diferentes.

Para comparar, mantenha host, bitrate, cabo e cena iguais. Se sentir um engasgo, salve o CSV do diagnóstico em até um minuto. Um pico já no primeiro pacote com as duas durações curtas ainda pode vir do host, do trajeto ou do agendamento local.

## Reprodução

Parta da tag miwire-box-340 e aplique as alterações do aplicativo. No submódulo moonlight-common-c em a7c918c4f0cdf6f4e9384a176afc947b8dd02dbf, aplique uma vez o arquivo receive341.patch com git apply. Inicialize os submódulos aninhados, use o NDK 29.0.14206865 e o perfil candidate341.gradle, com a chave da edição local. A chave não acompanha o projeto.
