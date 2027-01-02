# Lets the Graven app on your phone use this computer's graphics card. Run it again to update.
#
#   powershell -ExecutionPolicy Bypass -File install.ps1
#
# It needs Windows with an NVIDIA card, git, uv (https://docs.astral.sh/uv) and Tailscale, which has to be signed in with
# the same account as on the phone. It asks for no administrator rights and changes nothing in the firewall. Everything
# goes into one folder. Two things lie outside: a start-up shortcut, and one line in Tailscale's list of served programs.
#
#   install.ps1 -Remove    takes those two away and stops the station. The folder with your models stays.
param(
    # Until January 2027 the app was called Hexposure. A computer that has that folder keeps it, with its models.
    [string]$Folder = $(if (Test-Path "$env:LOCALAPPDATA\Hexposure\data") { "$env:LOCALAPPDATA\Hexposure" } else { "$env:LOCALAPPDATA\Graven" }),
    [string]$Name = $env:COMPUTERNAME,
    [int]$Port = 4390,
    [switch]$Remove
)
$ErrorActionPreference = 'Stop'
$ComfyVersion = '908b255d84823bcd8449ce149bdd1ef3706a6490' # v0.50.0
$Torch = '2.14.1'
$Source = 'https://github.com/amiriteorg/graven.git'
$Shortcut = Join-Path ([Environment]::GetFolderPath('Startup')) 'Graven.lnk'
$Old = Join-Path ([Environment]::GetFolderPath('Startup')) 'Hexposure.lnk'
$Script = Join-Path $Folder 'app\station\station.py'

function Step($text) { Write-Host "-- $text" }
# Windows PowerShell takes a program's harmless notes for errors, so only the exit code counts.
function Run([string]$program) {
    $ErrorActionPreference = 'Continue'
    & $program @args 2>&1 | ForEach-Object { "$_" } | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "$program $($args -join ' ') ended with $LASTEXITCODE" }
}
function Ask([string]$program) {
    $ErrorActionPreference = 'Continue'
    $text = & $program @args 2>$null | Out-String
    if ($LASTEXITCODE -ne 0) { throw "$program $($args -join ' ') ended with $LASTEXITCODE" }
    $text
}
function Stop-Station {
    Get-CimInstance Win32_Process -Filter "Name='pythonw.exe' OR Name='python.exe'" |
        Where-Object { $_.CommandLine -and $_.CommandLine.Contains($Folder + '\') -and ($_.CommandLine.Contains('station.py') -or $_.CommandLine.Contains('ComfyUI\main.py')) } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
}

if ($Remove) {
    Step 'Stopping the station'
    Stop-Station
    foreach ($one in $Shortcut, $Old) { if (Test-Path $one) { Remove-Item $one } }
    Run tailscale serve "--https=$Port" off
    Write-Host "Done. Your models and results are still in $Folder. Delete that folder if you don't want them any more."
    return
}

Step 'Checking what is here'
foreach ($tool in 'git', 'uv', 'tailscale', 'nvidia-smi') {
    if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) { throw "$tool is missing. Install it first, then run this again." }
}
$driver = (Ask nvidia-smi '--query-gpu=driver_version' '--format=csv,noheader').Trim().Split("`n")[0].Trim()
$major = [int]$driver.Split('.')[0]
if ($major -lt 570) { throw "The graphics driver $driver is too old. Install version 580 or newer with the NVIDIA app, then run this again." }
# The last PyTorch for cu128 is 2.11.0. Older kinds have no code for RTX 50 cards.
$cuda = if ($major -ge 580) { 'cu130' } else { 'cu128' }
if ($cuda -eq 'cu128') { $Torch = '2.11.0' }
if ($cuda -eq 'cu128') { Write-Warning "The graphics driver $driver is old. It works, but slower. Install version 580 or newer with the NVIDIA app, then run this again." }
$tail = Ask tailscale status --json | ConvertFrom-Json
$owner = $tail.User.($tail.Self.UserID.ToString()).LoginName
$address = $tail.Self.DNSName.TrimEnd('.')
if (-not $owner -or -not $address) { throw 'Tailscale is not signed in.' }
$served = (Ask tailscale serve status --json) | ConvertFrom-Json
$taken = $served.Web."${address}:$Port".Handlers.'/'.Proxy
if ($taken -and $taken -ne "http://127.0.0.1:$Port") { throw "Tailscale already serves $taken at port $Port. Choose another one with -Port." }

Step 'Getting Graven'
New-Item -ItemType Directory -Force $Folder | Out-Null
if (Test-Path "$Folder\app\.git") { Run git -C "$Folder\app" remote set-url origin $Source; Run git -C "$Folder\app" pull --ff-only --quiet }
else {
    Run git clone --quiet --depth 1 --filter=blob:none --sparse $Source "$Folder\app"
    Run git -C "$Folder\app" sparse-checkout set station
}

Step 'Getting ComfyUI'
if (-not (Test-Path "$Folder\ComfyUI\.git")) { Run git clone --quiet --filter=blob:none --no-checkout https://github.com/Comfy-Org/ComfyUI.git "$Folder\ComfyUI" }
else { Run git -C "$Folder\ComfyUI" fetch --quiet origin }
Run git -C "$Folder\ComfyUI" -c advice.detachedHead=false checkout --quiet $ComfyVersion

Step "Getting Python and PyTorch for driver $driver (about 3 GB the first time, a few minutes)"
Stop-Station
# If something fails from here on, such as the download, the station that was here before has to come back.
$stopped = $true
trap {
    $back = $Shortcut, $Old | Where-Object { Test-Path $_ } | Select-Object -First 1
    if ($stopped -and $back) { Start-Process $back }
    break
}
$python = "$Folder\python\Scripts\python.exe"
if (-not (Test-Path $python)) { Run uv venv --quiet --python 3.13 "$Folder\python" }
$have = try { (Ask $python -c "import importlib.metadata as m; print(m.version('torch'))").Trim() } catch { '' }
if ($have -ne "$Torch+$cuda") { Run uv pip install --quiet --python $python "torch==$Torch" torchvision --index-url "https://download.pytorch.org/whl/$cuda" --reinstall-package torch --reinstall-package torchvision }
Run uv pip install --quiet --python $python -r "$Folder\ComfyUI\requirements.txt" certifi
Run $python -c "import torch; assert torch.cuda.is_available(); x = torch.ones(8, 8, device='cuda'); assert x.mm(x).sum().item() == 512; print('PyTorch', torch.__version__, 'on', torch.cuda.get_device_name())"

Step 'Connecting it'
$data = "$Folder\data"
New-Item -ItemType Directory -Force $data | Out-Null
$settings = [ordered]@{ name = $Name; owners = @($owner); port = $Port; python = $python; comfy = "$Folder\ComfyUI\main.py" } | ConvertTo-Json
[IO.File]::WriteAllText("$data\config.json", $settings)
$link = (New-Object -ComObject WScript.Shell).CreateShortcut($Shortcut)
$link.TargetPath = "$Folder\python\Scripts\pythonw.exe"
$link.Arguments = "`"$Script`" --home `"$data`" serve"
$link.WorkingDirectory = $data
$link.Description = 'Lets the Graven app use the graphics card'
$link.Save()
if (Test-Path $Old) { Remove-Item $Old }
if (-not $taken) { Run tailscale serve --bg "--https=$Port" "http://127.0.0.1:$Port" }
Start-Process $link.TargetPath $link.Arguments -WorkingDirectory $data
$stopped = $false

Step 'Trying it'
$hello = $null
foreach ($i in 1..30) {
    Start-Sleep 1
    try { $hello = Invoke-RestMethod "https://${address}:$Port/v1/hello" -Headers @{ 'X-Hexposure' = '1' } -TimeoutSec 10; break } catch { $last = $_ }
}
if (-not $hello) { throw "The station doesn't answer: $last. Its own words are in $data\station.log." }
Write-Host ''
Write-Host "$($hello.name) is ready: $($hello.card), $([math]::Round($hello.free / 1e9)) GB of free space."
Write-Host "Open this address on your phone:  https://${address}:$Port"
