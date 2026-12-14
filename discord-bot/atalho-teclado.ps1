# ==============================================================================
# Gemini Chat - Atalho Global de Teclado no Windows (PowerShell 5.1+)
# Permite apertar F8 (ou outra tecla configurada no .env) em QUALQUER jogo/tela
# sem precisar dar Alt+Tab para o Discord!
# Shift + tecla interrompe a fala atual do Gemini.
# ==============================================================================

$ErrorActionPreference = 'Stop'

# Carrega HOTKEY_KEY, HOTKEY_PORT e HOTKEY_DISCORD_USER_ID do .env se existir
$envPath = Join-Path $PSScriptRoot '.env'
$hotkeyKey = 'F8'
$hotkeyPort = 25586
$discordUserId = ''

if (Test-Path $envPath) {
  Get-Content $envPath | ForEach-Object {
    $line = $_.Trim()
    if ($line -and -not $line.StartsWith('#') -and $line.Contains('=')) {
      $parts = $line.Split('=', 2)
      $k = $parts[0].Trim()
      $v = $parts[1].Trim()
      if ($k -eq 'HOTKEY_KEY' -and $v) { $hotkeyKey = $v }
      elseif ($k -eq 'HOTKEY_PORT' -and $v -match '^\d+$') { $hotkeyPort = [int]$v }
      elseif ($k -eq 'HOTKEY_DISCORD_USER_ID' -and $v) { $discordUserId = $v }
    }
  }
}

$vkMap = @{
  'F1' = 0x70; 'F2' = 0x71; 'F3' = 0x72; 'F4' = 0x73;
  'F5' = 0x74; 'F6' = 0x75; 'F7' = 0x76; 'F8' = 0x77;
  'F9' = 0x78; 'F10' = 0x79; 'F11' = 0x7A; 'F12' = 0x7B;
  'INSERT' = 0x2D; 'HOME' = 0x24; 'END' = 0x23; 'PAGEUP' = 0x21; 'PAGEDOWN' = 0x22;
  'PAUSE' = 0x13; 'SCROLLLOCK' = 0x91;
  'NUMPAD0' = 0x60; 'NUMPAD1' = 0x61; 'NUMPAD2' = 0x62; 'NUMPAD3' = 0x63; 'NUMPAD4' = 0x64;
  'NUMPAD5' = 0x65; 'NUMPAD6' = 0x66; 'NUMPAD7' = 0x67; 'NUMPAD8' = 0x68; 'NUMPAD9' = 0x69;
  'A' = 0x41; 'B' = 0x42; 'C' = 0x43; 'D' = 0x44; 'E' = 0x45; 'F' = 0x46; 'G' = 0x47;
  'H' = 0x48; 'I' = 0x49; 'J' = 0x4A; 'K' = 0x4B; 'L' = 0x4C; 'M' = 0x4D; 'N' = 0x4E;
  'O' = 0x4F; 'P' = 0x50; 'Q' = 0x51; 'R' = 0x52; 'S' = 0x53; 'T' = 0x54; 'U' = 0x55;
  'V' = 0x56; 'W' = 0x57; 'X' = 0x58; 'Y' = 0x59; 'Z' = 0x5A
}

$modifiers = 0x4000 # MOD_NOREPEAT
$keyToken = ''
foreach ($part in ($hotkeyKey -split '\+')) {
  $t = $part.Trim().ToUpperInvariant()
  if ($t -eq 'CTRL' -or $t -eq 'CONTROL') { $modifiers = $modifiers -bor 0x0002 }
  elseif ($t -eq 'ALT') { $modifiers = $modifiers -bor 0x0001 }
  elseif ($t -eq 'SHIFT') { $modifiers = $modifiers -bor 0x0004 }
  elseif ($t -eq 'WIN') { $modifiers = $modifiers -bor 0x0008 }
  else { $keyToken = $t }
}

if (-not $vkMap.ContainsKey($keyToken)) {
  Write-Host "[ERRO] Tecla '$hotkeyKey' nao reconhecida. Exemplos: F8, F9, Alt+V, Ctrl+Alt+G, Numpad0." -ForegroundColor Red
  exit 1
}
$vkCode = [uint32]$vkMap[$keyToken]

Add-Type @"
using System;
using System.Runtime.InteropServices;

public static class GeminiGlobalHotkey {
    [StructLayout(LayoutKind.Sequential)]
    public struct MSG {
        public IntPtr hwnd;
        public uint message;
        public IntPtr wParam;
        public IntPtr lParam;
        public uint time;
        public int pt_x;
        public int pt_y;
    }

    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool RegisterHotKey(IntPtr hWnd, int id, uint fsModifiers, uint vk);

    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool UnregisterHotKey(IntPtr hWnd, int id);

    [DllImport("user32.dll")]
    public static extern int GetMessage(out MSG lpMsg, IntPtr hWnd, uint wMsgFilterMin, uint wMsgFilterMax);
}
"@

$HOTKEY_PTT_ID = 1
$HOTKEY_STOP_ID = 2
$WM_HOTKEY = 0x0312
$stopModifiers = $modifiers -bor 0x0004 # Shift + tecla

$ok1 = [GeminiGlobalHotkey]::RegisterHotKey([IntPtr]::Zero, $HOTKEY_PTT_ID, [uint32]$modifiers, $vkCode)
if (-not $ok1) {
  Write-Host "[ERRO] Nao foi possivel registrar a tecla global '$hotkeyKey' (outro programa pode estar usando). Troque HOTKEY_KEY no .env." -ForegroundColor Red
  exit 1
}
$ok2 = [GeminiGlobalHotkey]::RegisterHotKey([IntPtr]::Zero, $HOTKEY_STOP_ID, [uint32]$stopModifiers, $vkCode)

$baseUrl = "http://127.0.0.1:$hotkeyPort"
Write-Host "=================================================================" -ForegroundColor Cyan
Write-Host " Gemini Chat - Atalho Global de Voz ATIVO!" -ForegroundColor Green
Write-Host "  - Aperte [$hotkeyKey] em qualquer tela/jogo -> Abrir mic do Gemini" -ForegroundColor White
if ($ok2) {
  Write-Host "  - Aperte [Shift+$hotkeyKey] -> Parar fala atual do Gemini" -ForegroundColor White
}
Write-Host "  - Bot local: $baseUrl" -ForegroundColor DarkGray
Write-Host "  - Feche esta janela ou aperte Ctrl+C para desativar." -ForegroundColor DarkGray
Write-Host "=================================================================" -ForegroundColor Cyan

try {
  $msg = New-Object GeminiGlobalHotkey+MSG
  while ([GeminiGlobalHotkey]::GetMessage([ref]$msg, [IntPtr]::Zero, 0, 0) -gt 0) {
    if ($msg.message -eq $WM_HOTKEY) {
      $id = $msg.wParam.ToInt32()
      if ($id -eq $HOTKEY_PTT_ID) {
        try {
          $bodyObj = @{ visibility = 'PUBLIC' }
          if ($discordUserId) { $bodyObj.discordUserId = $discordUserId }
          $json = $bodyObj | ConvertTo-Json -Compress
          $res = Invoke-RestMethod -Uri "$baseUrl/ptt" -Method Post -ContentType 'application/json' -Body $json -TimeoutSec 3
          if ($res.ok) {
            [Console]::Beep(880, 80)
            Write-Host "[$(Get-Date -Format 'HH:mm:ss')] Microfone do Gemini ABERTO! Pode falar..." -ForegroundColor Green
          } else {
            [Console]::Beep(300, 150)
            Write-Host "[$(Get-Date -Format 'HH:mm:ss')] Aviso: $($res.message)" -ForegroundColor Yellow
          }
        } catch {
          [Console]::Beep(250, 180)
          Write-Host "[$(Get-Date -Format 'HH:mm:ss')] Falha ao falar com o bot ($($_.Exception.Message)). O 'npm start' esta rodando?" -ForegroundColor Red
        }
      } elseif ($id -eq $HOTKEY_STOP_ID) {
        try {
          $null = Invoke-RestMethod -Uri "$baseUrl/stop-tts" -Method Post -ContentType 'application/json' -Body '{}' -TimeoutSec 3
          [Console]::Beep(520, 70)
          Write-Host "[$(Get-Date -Format 'HH:mm:ss')] Fala do Gemini interrompida." -ForegroundColor Cyan
        } catch {
          Write-Host "[$(Get-Date -Format 'HH:mm:ss')] Bot indisponivel." -ForegroundColor Yellow
        }
      }
    }
  }
} finally {
  [void][GeminiGlobalHotkey]::UnregisterHotKey([IntPtr]::Zero, $HOTKEY_PTT_ID)
  if ($ok2) { [void][GeminiGlobalHotkey]::UnregisterHotKey([IntPtr]::Zero, $HOTKEY_STOP_ID) }
}
