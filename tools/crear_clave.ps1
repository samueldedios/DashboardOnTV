# SPDX-License-Identifier: GPL-3.0-only
<#
Crea la clave con la que se firman las versiones de DashboardOnTV. Se usa una sola vez, en la PC de quien publica.

    powershell -ExecutionPolicy Bypass -File .\crear_clave.ps1

Qué hace:
  1. Inicia sesión en GitHub con su programa oficial (gh), en el navegador.
  2. Crea en memoria una clave RSA de 4096 bits y una contraseña aleatoria de 40 caracteres.
  3. Guarda una copia cifrada con esa contraseña en Documentos\DashboardOnTV-firma.
  4. Copia la contraseña al portapapeles, sin mostrarla, para pegarla en un gestor de contraseñas.
  5. Guarda ambas en GitHub, en un entorno que solo pueden usar las ramas develop y main.
  6. Pide a GitHub que publique la versión.

La clave no se escribe sin cifrar en el disco ni se envía a otro lugar que GitHub.
#>
param(
    [string]$Repositorio = 'samueldedios/DashboardOnTV',
    [string]$Carpeta = (Join-Path ([Environment]::GetFolderPath('MyDocuments')) 'DashboardOnTV-firma'),
    # Solo para probar el script: crea la clave en la carpeta y no toca GitHub ni el portapapeles.
    [switch]$Prueba
)
$ErrorActionPreference = 'Stop'
$OutputEncoding = New-Object System.Text.ASCIIEncoding
# PowerShell 5.1 antepone una marca invisible (BOM) a lo que envía a otro programa; así no lo hace.
try { [Console]::InputEncoding = New-Object System.Text.UTF8Encoding $false } catch { Write-Verbose 'Sin consola.' }
$entorno = 'publicar'

function Invoke-Gh {
    param([string[]]$Argumentos, [string]$Entrada)
    # Los datos secretos van por la entrada estándar: en los argumentos los vería cualquier programa.
    if ($Entrada) { $salida = $Entrada | & gh @Argumentos } else { $salida = & gh @Argumentos }
    if ($LASTEXITCODE -ne 0) { throw "GitHub no aceptó el pedido: gh $($Argumentos[0]) $($Argumentos[1])" }
    $salida
}

function New-Contrasena {
    # 40 letras y números al azar, sin sesgo: se descartan los valores que no reparten parejo.
    $letras = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'
    $azar = [Security.Cryptography.RandomNumberGenerator]::Create()
    $byte = New-Object byte[] 1
    $texto = New-Object Text.StringBuilder
    while ($texto.Length -lt 40) {
        $azar.GetBytes($byte)
        if ($byte[0] -lt 256 - 256 % $letras.Length) { [void]$texto.Append($letras[$byte[0] % $letras.Length]) }
    }
    $texto.ToString()
}

function Set-Portapapeles([string]$Texto) {
    # Estos formatos le piden a Windows que no lo guarde en el historial (Win+V) ni lo sincronice.
    Add-Type -AssemblyName System.Windows.Forms
    $datos = New-Object Windows.Forms.DataObject
    $datos.SetData([Windows.Forms.DataFormats]::UnicodeText, $Texto)
    foreach ($formato in 'ExcludeClipboardContentFromMonitorProcessing', 'CanIncludeInClipboardHistory', 'CanUploadToCloudClipboard') {
        $datos.SetData($formato, (New-Object IO.MemoryStream (, [byte[]](0, 0, 0, 0))))
    }
    [Windows.Forms.Clipboard]::SetDataObject($datos, $true)
}

$archivo = Join-Path $Carpeta 'dashboardontv-firma.p12'
if (Test-Path $archivo) { throw "Ya existe una clave en $archivo. Muévela a otro lugar si de verdad quieres crear otra." }

if (-not $Prueba) {
    if (-not (Get-Command gh -ErrorAction SilentlyContinue)) {
        Write-Host 'Instalando GitHub CLI, el programa oficial de GitHub...'
        winget install --id GitHub.cli --exact --source winget
        $env:Path = [Environment]::GetEnvironmentVariable('Path', 'Machine') + ';' + [Environment]::GetEnvironmentVariable('Path', 'User')
        if (-not (Get-Command gh -ErrorAction SilentlyContinue)) { throw 'No se pudo instalar gh. Instálalo desde https://cli.github.com y repite.' }
    }
    $ErrorActionPreference = 'Continue'
    & gh auth status --hostname github.com *> $null
    $conectado = $LASTEXITCODE -eq 0
    $ErrorActionPreference = 'Stop'
    if (-not $conectado) { & gh auth login --hostname github.com --git-protocol https --web; if ($LASTEXITCODE -ne 0) { throw 'No se inició sesión en GitHub.' } }
    if ((Invoke-Gh @('api', "repos/$Repositorio", '--jq', '.permissions.admin')) -ne 'true') { throw "Esta cuenta no administra $Repositorio." }

    # El entorno entrega los secretos solo a las ramas que publican, nunca a un pull request.
    [void](Invoke-Gh @('api', '-X', 'PUT', "repos/$Repositorio/environments/$entorno", '--input', '-') '{"deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}')
    $permitidas = @(Invoke-Gh @('api', "repos/$Repositorio/environments/$entorno/deployment-branch-policies", '--jq', '.branch_policies[].name'))
    foreach ($rama in 'develop', 'main') {
        if ($permitidas -notcontains $rama) { [void](Invoke-Gh @('api', '-X', 'POST', "repos/$Repositorio/environments/$entorno/deployment-branch-policies", '-f', "name=$rama")) }
    }
    if (@(Invoke-Gh @('secret', 'list', '--repo', $Repositorio, '--env', $entorno, '--json', 'name', '--jq', '.[].name')) -contains 'FIRMA_KEYSTORE') {
        Write-Warning 'GitHub ya tiene una clave. Si la cambias, habrá que reinstalar la app en todas las TV.'
        if ((Read-Host 'Escribe REEMPLAZAR para continuar') -cne 'REEMPLAZAR') { return }
    }
}

Write-Host 'Creando la clave...'
$rsa = New-Object Security.Cryptography.RSACng 4096
$pedido = New-Object Security.Cryptography.X509Certificates.CertificateRequest 'CN=Samuel Dedios, O=DashboardOnTV', $rsa,
    ([Security.Cryptography.HashAlgorithmName]::SHA256), ([Security.Cryptography.RSASignaturePadding]::Pkcs1)
$hoy = [DateTimeOffset]::UtcNow
$certificado = $pedido.CreateSelfSigned($hoy.AddDays(-1), $hoy.AddYears(50))
$contrasena = New-Contrasena
$p12 = $certificado.Export([Security.Cryptography.X509Certificates.X509ContentType]::Pkcs12, $contrasena)
$sha = [Security.Cryptography.SHA256]::Create()
$huella = [BitConverter]::ToString($sha.ComputeHash($certificado.RawData)).Replace('-', '').ToLower()

[void](New-Item -ItemType Directory -Force $Carpeta)
[IO.File]::WriteAllBytes($archivo, $p12)
# Relee la copia: si no abre con la contraseña, no sirve como respaldo.
$copia = New-Object Security.Cryptography.X509Certificates.X509Certificate2 $archivo, $contrasena
if (-not $copia.HasPrivateKey -or $copia.Thumbprint -ne $certificado.Thumbprint) { throw 'La copia de la clave no se pudo comprobar.' }

if ($Prueba) {
    [IO.File]::WriteAllText((Join-Path $Carpeta 'contrasena.txt'), $contrasena)
    [IO.File]::WriteAllText((Join-Path $Carpeta 'huella.txt'), $huella)
    return
}

Set-Portapapeles $contrasena
Write-Host ''
Write-Host 'La contraseña está en el portapapeles. Pégala ahora en tu gestor de contraseñas; no se volverá a mostrar.' -ForegroundColor Yellow
while ((Read-Host 'Cuando esté guardada, escribe LISTO') -ne 'LISTO') {}

[void](Invoke-Gh @('secret', 'set', 'FIRMA_KEYSTORE', '--repo', $Repositorio, '--env', $entorno) ([Convert]::ToBase64String($p12)))
[void](Invoke-Gh @('secret', 'set', 'FIRMA_CLAVE', '--repo', $Repositorio, '--env', $entorno) $contrasena)
[Windows.Forms.Clipboard]::Clear()
$contrasena = $null

# Una versión anterior de estas instrucciones los guardaba para todo el repositorio.
foreach ($nombre in @(Invoke-Gh @('secret', 'list', '--repo', $Repositorio, '--json', 'name', '--jq', '.[].name'))) {
    if ($nombre -in 'FIRMA_KEYSTORE', 'FIRMA_CLAVE') { [void](Invoke-Gh @('secret', 'delete', $nombre, '--repo', $Repositorio)) }
}
[void](Invoke-Gh @('workflow', 'run', 'pruebas.yml', '--repo', $Repositorio, '--ref', 'develop'))

Write-Host ''
Write-Host 'Listo. GitHub está publicando la versión; tarda unos minutos.' -ForegroundColor Green
Write-Host "Copia cifrada: $archivo. Guarda otra fuera de esta PC, por ejemplo en una memoria USB."
Write-Host "Huella de la clave (es pública): $huella"
Write-Host "Versiones: https://github.com/$Repositorio/releases"
