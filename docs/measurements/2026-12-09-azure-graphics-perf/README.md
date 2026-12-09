# Engasgos periódicos na Azure com Vibepollo e MiWire

Em 9 de dezembro de 2026, a stream do Overwatch na Azure teve cortes recorrentes a cada **166,73 segundos**. O host usava uma NVIDIA A10-24Q com driver 596.86, WGC variável, tela virtual de 60 Hz, NVENC e Vibepollo 2.24.21. O MiWire Box 339 usava 1080p60, HEVC e **80 Mb/s**. O Vibepollo confirmou **80.000 kb/s** na negociação e `pacing_group_demand_limit = true`.

## Reaplicar numa VM recriada

Use este procedimento para o padrão de engasgos descrito abaixo. Em uma sessão do PowerShell como administrador, no diretório deste guia, rode:

```powershell
.\Set-GraphicsPerfTrigger.ps1 -Action Status
.\Set-GraphicsPerfTrigger.ps1 -Action Apply
.\Set-GraphicsPerfTrigger.ps1 -Action Status
```

O script verifica a configuração conhecida do `GraphicsPerfSvc`, exporta o gatilho atual para `MiWire\GraphicsPerfSvc` na pasta local de dados do usuário, remove o gatilho automático e encerra o serviço de monitoramento se ele estiver em execução. Após a aplicação, `Status` deve exibir `StartType = Manual` e `AutomaticTrigger = False`. O script recusa configurações de gatilho diferentes da configuração medida. Use `-WhatIf` para conferir a ação antes de aplicá-la.

O ajuste foi aplicado com a transmissão ativa. Na VM nova, use o mesmo perfil de 1080p60 e 80 Mb/s e confira se o arquivo de configuração do Vibepollo contém `pacing_group_demand_limit = true`. O script opera apenas no gatilho do serviço do Windows.

## Reverter

```powershell
.\Set-GraphicsPerfTrigger.ps1 -Action Restore
.\Set-GraphicsPerfTrigger.ps1 -Action Status
```

O comando restaura o gatilho de início original pelo Gerenciador de Controle de Serviços. `AutomaticTrigger` deve voltar a indicar `True`. O gatilho volta a iniciar o serviço quando o Windows solicitar a coleta. O backup exportado na VM fica disponível para auditoria.

## Como o atraso foi localizado

- O PktMon registrou um corte de **78,10 ms** entre os quadros **29873 e 29874** já no adaptador virtual da Azure. A thread de envio ficou esperando o próximo quadro codificado. A thread de captura estava em `ipc_session_t::wait_for_frame`, aguardando o helper do WGC.
- No quadro **49876**, o ETW registrou **91,54 ms** entre chamadas de apresentação do Overwatch e **75,08 ms** entre eventos consecutivos do compositor DWM. As pilhas mostraram ambas as threads esperando pelo recurso compartilhado do adaptador em `dxgkrnl!DXGADAPTER::AcquireCoreResourceShared`.
- No quadro **69876**, os dois despertares vieram da mesma thread do `GraphicsPerfSvc`. A pilha de liberação passou por `DxgkEtwEnableCallback`, `DxgkReportGlobalState` e `DXGADAPTER::ReleaseCoreResource`. O intervalo de fim de envio desse quadro foi **75,33 ms**.

## Verificação antes e depois

Cada linha mostra o maior intervalo entre fins de envio em uma janela de quatro segundos centrada na ocorrência medida ou prevista. O horário é local da VM, UTC−04:00. O intervalo é calculado com o relógio monotônico do host.

| Estado do gatilho | Centro da janela | Pares de quadros | Maior intervalo |
| --- | --- | ---: | ---: |
| Automático | 05:52:22,262 | 237 | 78,109 ms |
| Automático | 05:55:08,996 | 237 | 81,632 ms |
| Automático | 05:57:55,730 | 237 | 75,333 ms |
| Removido | 06:00:42,464 | 239 | 31,635 ms |
| Removido | 06:03:29,198 | 240 | 17,584 ms |

Retirei o gatilho às **06:00:32,963**. Até **06:03:45,127**, houve **11.530 pares de quadros consecutivos** na mesma sessão, **zero intervalos de 50 ms ou mais** e máximo de **33,012 ms**. O log do Vibepollo registrou zero pausas de pelo menos 8 ms entre lotes do mesmo quadro nessa janela. O hash do arquivo de configuração do host permaneceu igual e os **80 Mb/s** continuaram negociados.

O [registro de verificação](verificacao.txt) contém o extrato da medição. O teste cobriu dois ciclos previstos nessa VM e mediu o corte periódico no host. Validei a consulta com `Status` e a simulação da reversão com `Restore -WhatIf` no Windows PowerShell 5.1 e no PowerShell 7. A reaplicação em uma VM recém-criada ainda precisa ser verificada com `Status` e uma sessão de jogo que atravesse pelo menos dois ciclos.
