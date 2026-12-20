## MiWire Box GLES 340 para Xiaomi TV Box S de 3ª geração

APK ARMv7 com perfil de 1080p60, HEVC e saída direta pelo MediaCodec. Use o arquivo **MiWire-Box-GLES-340-ARMv7.apk**. Esta edição tem identidade própria e pode atualizar a GLES 337, 338 ou 339 da mesma série sem desinstalar. O pacote é `com.miwire.teste.gles.pulsefree`. A assinatura difere da edição universal.

### Configuração validada no Overwatch

- 1920 × 1080 a 60 FPS, HEVC, saída Direct, ritmo Mi Box S Gen 3 a 60 Hz com baixa latência e decodificação síncrona.
- Durante a transmissão, abra o menu rápido, entre no diagnóstico da Mi Box e marque **Testar recuperação a 60 Hz**. A opção vale para a sessão. Ao reconectar, ative-a novamente.
- Deixe **Testar reserva adaptativa** desativado. Use o mouse em modo relativo. A conexão do teste foi Ethernet.

No teste da Box, o usuário relatou 60 FPS recebidos, decodificados, liberados e na superfície, com o mouse leve e preciso. Em outra amostra da mesma configuração, a superfície registrou 59,7 FPS e P50, P95 e P99 de 16,7 ms em 512 intervalos. Os resultados dependem do host, da rede e da tela.

### Mudanças desde a GLES 335

- **336** — remoção das atualizações periódicas no canto da tela associadas ao piscar e painel de estatísticas opcional.
- **337** — separação entre a recepção UDP e a entrada do decoder no perfil da Box, tratamento da volta do relógio RTP e medição da apresentação pela Surface.
- **338** — recuperação a 60 Hz e reserva adaptativa opcionais, diagnóstico local em CSV de até 4.096 quadros, rotas por PC, recuperação do áudio e correções de controle, USB e captura do mouse.
- **339** — verificação dos buffers de quadros-chave, correção de percentis, contagem de perdas e tempo de montagem, tratamento de reinício do relógio, cancelamento de sessões e isolamento do VBAN.
- **340** — ajuste do momento de apresentação com base nos prazos do Android, redução do trabalho do painel e do consumo de memória do CSV, liberação de botões ao perder o foco e recuperação de escritas parciais de áudio.

### Verificação

713 testes Java aprovados, uma combinação ignorada pelo próprio teste e nenhum novo apontamento no Android Lint. A rodada local excluiu testes instrumentados e classes dependentes de Robolectric. As bibliotecas ARMv7 foram mantidas da 339. O APK publicado é o mesmo usado no teste da Box.

**SHA-256 do APK** `5fdafef8f352fa5fe8c296c256acecce3109fab59b3d79c818c8011461c06139`

**SHA-256 do certificado** `88def7d46f85d76c2b911c8f8ad48e0eccc41f0b1cf9cad83b020c6895d65d8a`
