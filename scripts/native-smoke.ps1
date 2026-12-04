#Requires -Version 7.2
#
# native-smoke.ps1 <ingot.exe> [expected-version]. The Windows twin of native-smoke.sh (ING-66):
# runs a native ingot binary through every command against local git fixture repositories, so a
# Windows native image that lacks reachability metadata, or a command that breaks on Windows
# paths, fails before it is released. Needs only PowerShell 7 and git. Run by
# `./gradlew :ingot-cli:nativeSmokeTest` on Windows and by the native workflow. The steps and the
# expected output are the same as in native-smoke.sh; a new command belongs in both.
param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Bin,
    [Parameter(Position = 1)][string]$Expected = ''
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false # exit codes are checked one by one below

if (-not (Test-Path -LiteralPath $Bin -PathType Leaf)) {
    [Console]::Error.WriteLine("native-smoke: $Bin is not a file")
    exit 1
}
$Bin = (Resolve-Path -LiteralPath $Bin).Path

# Ingot writes UTF-8 to a pipe; decode it as such.
try { [Console]::OutputEncoding = [Text.UTF8Encoding]::new($false) } catch { }

# A short temporary directory: RUNNER_TEMP on GitHub runners, whose TEMP is an 8.3 short name.
$base = if ($env:RUNNER_TEMP) { $env:RUNNER_TEMP } else { [IO.Path]::GetTempPath() }
$tmp = Join-Path $base ('ingot-smoke-' + [Guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Path $tmp | Out-Null
$tmp = (Get-Item -LiteralPath $tmp).FullName

function Fail([string]$Message) { throw "native-smoke: $Message" }
function Step([string]$Message) { Write-Output "native-smoke: $Message" }
function Expect([string]$Out, [string]$Needle, [string]$What) {
    if (-not $Out.Contains($Needle)) { Fail "${What}: expected `"$Needle`" in: $Out" }
}
function Write-Text([string]$Path, [string]$Text) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Path) | Out-Null
    [IO.File]::WriteAllText($Path, $Text, [Text.UTF8Encoding]::new($false))
}
# file:///C:/... on Windows; file:///tmp/... where the script also runs (macOS, Linux).
function FileUrl([string]$Path) { 'file://' + ($(if ($Path.StartsWith('/')) { '' } else { '/' })) + ($Path -replace '\\', '/') }

# Runs ingot with exactly the given arguments; returns its standard output as one string and
# leaves the exit code in $script:code. Standard error goes to the console.
$script:code = 0
function Ingot([string[]]$A) {
    $o = & $Bin @A
    $script:code = $LASTEXITCODE
    return (@($o) -join "`n")
}
# Ingot that must succeed.
function Ok([string[]]$A) {
    $o = Ingot $A
    if ($script:code -ne 0) { Fail "ingot $($A -join ' ') exited with $script:code" }
    return $o
}
# Ingot with INGOT_HOME (or another variable) set for one command.
function With-Env([string]$Name, [string]$Value, [scriptblock]$Block) {
    $old = [Environment]::GetEnvironmentVariable($Name)
    [Environment]::SetEnvironmentVariable($Name, $Value)
    try { & $Block } finally { [Environment]::SetEnvironmentVariable($Name, $old) }
}
function G([string]$Dir, [string[]]$A) {
    & git -C $Dir -c user.name=smoke -c user.email=smoke@example.com -c commit.gpgsign=false -c tag.gpgsign=false @A
    if ($LASTEXITCODE -ne 0) { Fail "git $($A -join ' ') exited with $LASTEXITCODE in $Dir" }
}

$saved = @{}
foreach ($n in 'INGOT_HOME', 'GIT_CONFIG_NOSYSTEM', 'GIT_CONFIG_GLOBAL') { $saved[$n] = [Environment]::GetEnvironmentVariable($n) }
$env:INGOT_HOME = Join-Path $tmp 'home'
$env:GIT_CONFIG_NOSYSTEM = '1'
$env:GIT_CONFIG_GLOBAL = Join-Path $tmp 'gitconfig'
Write-Text $env:GIT_CONFIG_GLOBAL ''

try {
    # A two-level graph: app -> lib -> base, each a real repository tagged v1.0.0.
    function Repo([string]$Name, [string]$Dependency = '') {
        $d = Join-Path $tmp "repos\$Name"
        Write-Text (Join-Path $d 'ingot.toml') ("[package]`nname = `"$Name`"`n`n[dependencies]`n" + $Dependency)
        Write-Text (Join-Path $d "src\main\java\${Name}Smoke.java") "class ${Name}Smoke {}`n"
        G $d @('init', '-q', '-b', 'main')
        G $d @('add', '-A')
        G $d @('commit', '-qm', 'init')
        G $d @('tag', 'v1.0.0')
    }
    Repo 'base'
    Repo 'lib' "`"example.com/smoke/base`" = { version = `"1.0.0`", git = `"$(FileUrl (Join-Path $tmp 'repos\base'))`" }`n"

    $app = Join-Path $tmp 'app'

    Step '--version'
    $out = Ok @('--version')
    Expect $out 'ingot ' '--version'
    if ($Expected -and $out -ne "ingot $Expected") { Fail "--version printed `"$out`", expected `"ingot $Expected`"" }

    Step '--help'
    Expect (Ok @('--help')) 'Usage: ingot' '--help'

    Step 'usage error exits with 2'
    $null = Ingot @('no-such-command') 2>$null
    if ($script:code -ne 2) { Fail "an unknown command exited with $script:code, expected 2" }

    Step 'init'
    New-Item -ItemType Directory -Path $app | Out-Null
    Expect (Ok @('-C', $app, 'init', '--yes')) 'wrote ingot.toml' 'init'
    if (-not (Test-Path -LiteralPath (Join-Path $app 'ingot.toml'))) { Fail 'init wrote no ingot.toml' }
    [IO.File]::AppendAllText((Join-Path $app 'ingot.toml'),
        "`n`"example.com/smoke/lib`" = { version = `"1.0.0`", git = `"$(FileUrl (Join-Path $tmp 'repos\lib'))`" }`n")

    Step 'lock'
    $out = Ok @('-C', $app, 'lock')
    Expect $out 'resolved 2 packages (2 git, 0 maven)' 'lock'
    Expect $out 'wrote ingot.lock' 'lock'

    Step 'lock --locked (no-op fast path)'
    $out = Ok @('-C', $app, 'lock', '--locked')
    Expect $out 'from ingot.lock and the cache' 'lock --locked'
    Expect $out 'ingot.lock is up to date' 'lock --locked'

    Step 'resolve'
    Expect (Ok @('-C', $app, 'resolve')) 'example.com/smoke/base 1.0.0' 'resolve'

    Step 'tree'
    Expect (Ok @('-C', $app, 'tree')) 'example.com/smoke/lib 1.0.0' 'tree'

    Step 'why, why-not'
    Expect (Ok @('-C', $app, 'why', 'example.com/smoke/base')) '<- decisive' 'why'
    Expect (Ok @('-C', $app, 'why', 'example.com/smoke/base', '--json')) 'ingot.why/1' 'why --json'
    Expect (Ok @('-C', $app, 'why-not', 'example.com/smoke/base', '2.0.0', '--json')) '"reason": "major"' 'why-not --json'

    Step 'fetch --verify'
    Expect (Ok @('-C', $app, 'fetch', '--verify')) 'verified 2 packages' 'fetch'

    Step 'model'
    Expect (Ok @('-C', $app, 'model')) 'ingot.model/1' 'model'

    Step 'model --no-fetch, resolve --json'
    Expect (Ok @('-C', $app, 'model', '--no-fetch')) 'ingot.model/1' 'model --no-fetch'
    Expect (Ok @('-C', $app, 'resolve', '--json')) 'ingot.model/1' 'resolve --json'

    Step 'lock --refresh, fetch --refresh'
    Expect (Ok @('-C', $app, 'lock', '--refresh')) 'ingot.lock is up to date' 'lock --refresh'
    Expect (Ok @('-C', $app, 'fetch', '--refresh')) '2 packages' 'fetch --refresh'

    # A copy of app whose [package] table opts in to a transport (vendor, import).
    function Transport([string]$Name) {
        $d = Join-Path $tmp "app-$Name"
        New-Item -ItemType Directory -Path $d | Out-Null
        Copy-Item -LiteralPath (Join-Path $app 'ingot.lock') -Destination $d
        $lines = foreach ($l in [IO.File]::ReadAllLines((Join-Path $app 'ingot.toml'))) {
            $l
            if ($l -eq '[package]') { "transport = `"$Name`"" }
        }
        Write-Text (Join-Path $d 'ingot.toml') (($lines -join "`n") + "`n")
        return $d
    }

    Step 'vendor, vendor --verify'
    $vendored = Transport 'vendor'
    Expect (Ok @('-C', $vendored, 'vendor')) 'vendor' 'vendor'
    if (-not (Test-Path -LiteralPath (Join-Path $vendored 'vendor\ingot') -PathType Container)) { Fail 'vendor wrote no vendor/ingot' }
    $null = Ok @('-C', $vendored, 'vendor', '--verify')

    Step 'fetch --export, fetch --import'
    $bundle = Join-Path $tmp 'bundle'
    Expect (Ok @('-C', $app, 'fetch', '--export', $bundle)) 'exported 2 packages' 'fetch --export'
    $imported = Transport 'import'
    With-Env 'INGOT_HOME' (Join-Path $tmp 'import-home') {
        $null = Ok @('-C', $imported, 'fetch', '--import', $bundle)
        $null = Ok @('-C', $imported, 'lock', '--locked')
    }

    Step 'ide sync'
    $null = Ok @('-C', $app, 'ide', 'sync')
    if (-not (Test-Path -LiteralPath (Join-Path $app '.classpath'))) { Fail 'ide sync wrote no .classpath' }
    if (-not (Test-Path -LiteralPath (Join-Path $app '.idea') -PathType Container)) { Fail 'ide sync wrote no .idea' }

    Step 'store link modes'
    foreach ($mode in 'clone', 'hardlink', 'copy') {
        With-Env 'INGOT_STORE_LINK' $mode {
            With-Env 'INGOT_HOME' (Join-Path $tmp "home-$mode") {
                $null = Ok @('-C', $app, 'fetch')
            }
        }
    }

    Step 'store status, store prune'
    Expect (Ok @('store', 'status')) 'store' 'store status'
    $null = Ok @('store', 'prune')

    Step 'outdated, update'
    $libRepo = Join-Path $tmp 'repos\lib'
    Write-Text (Join-Path $libRepo 'src\main\java\libSmoke2.java') "class libSmoke2 {}`n"
    G $libRepo @('add', '-A')
    G $libRepo @('commit', '-qm', 'two')
    G $libRepo @('tag', 'v1.1.0')
    Expect (Ok @('-C', $app, 'outdated')) '1.1.0' 'outdated'
    Expect (Ok @('-C', $app, 'outdated', '--format', 'json')) 'ingot.outdated/1' 'outdated --format json'
    $null = Ingot @('-C', $app, 'outdated', '--exit-code')
    if ($script:code -ne 3) { Fail "outdated --exit-code exited with $script:code, expected 3" }
    $null = Ok @('-C', $app, 'update', 'example.com/smoke/lib')
    Expect ([IO.File]::ReadAllText((Join-Path $app 'ingot.lock'))) '1.1.0' 'update'
    $null = Ok @('-C', $app, 'lock', '--locked')

    Step 'sbom, licenses, licenses --policy'
    Expect (Ok @('-C', $app, 'sbom')) '"bomFormat": "CycloneDX"' 'sbom'
    Expect (Ok @('-C', $app, 'sbom', '--format', 'spdx', '--timestamp', '2026-12-01T00:00:00Z')) '"spdxVersion": "SPDX-2.3"' 'sbom --format spdx'
    Expect (Ok @('-C', $app, 'licenses')) 'PACKAGE' 'licenses'
    Expect (Ok @('-C', $app, 'licenses', '--json')) 'ingot.licenses/1' 'licenses --json'
    $policy = Join-Path $tmp 'license-policy.toml'
    Write-Text $policy "allow = [`"Apache-2.0`", `"MIT`"]`n"
    $null = Ingot @('-C', $app, 'licenses', '--policy', $policy)
    if ($script:code -ne 3) { Fail "licenses --policy exited with $script:code, expected 3 (the fixtures declare no license)" }

    Step 'lsp initialize, didOpen, completion, hover, shutdown, exit'
    # The base protocol counts bytes, so the session is written as bytes and fed to the
    # process unchanged, never through a PowerShell pipeline.
    $uri = FileUrl (Join-Path $app 'ingot.toml')
    $doc = '[package]\nname = \"app\"\n\n[dependencies]\n\"example.com/smoke/lib\" = { version = \"1.0.0\" }\n'
    $messages = @(
        '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"processId":null,"rootUri":null,"capabilities":{}}}'
        '{"jsonrpc":"2.0","method":"initialized","params":{}}'
        '{"jsonrpc":"2.0","method":"textDocument/didOpen","params":{"textDocument":{"uri":"' + $uri + '","languageId":"toml","version":1,"text":"' + $doc + '"}}}'
        '{"jsonrpc":"2.0","id":3,"method":"textDocument/completion","params":{"textDocument":{"uri":"' + $uri + '"},"position":{"line":5,"character":0}}}'
        '{"jsonrpc":"2.0","id":4,"method":"textDocument/hover","params":{"textDocument":{"uri":"' + $uri + '"},"position":{"line":4,"character":3}}}'
        '{"jsonrpc":"2.0","method":"textDocument/didClose","params":{"textDocument":{"uri":"' + $uri + '"}}}'
        '{"jsonrpc":"2.0","id":2,"method":"shutdown"}'
        '{"jsonrpc":"2.0","method":"exit"}'
    )
    $session = [IO.MemoryStream]::new()
    foreach ($m in $messages) {
        $body = [Text.Encoding]::UTF8.GetBytes($m)
        $header = [Text.Encoding]::ASCII.GetBytes("Content-Length: $($body.Length)`r`n`r`n")
        $session.Write($header, 0, $header.Length)
        $session.Write($body, 0, $body.Length)
    }
    $lspIn = Join-Path $tmp 'lsp.in'
    $lspOut = Join-Path $tmp 'lsp.out'
    [IO.File]::WriteAllBytes($lspIn, $session.ToArray())
    $p = Start-Process -FilePath $Bin -ArgumentList 'lsp', '--stdio' -NoNewWindow -Wait -PassThru `
        -RedirectStandardInput $lspIn -RedirectStandardOutput $lspOut -RedirectStandardError (Join-Path $tmp 'lsp.err')
    if ($p.ExitCode -ne 0) { Fail "lsp exited with $($p.ExitCode) after shutdown and exit" }
    $out = [IO.File]::ReadAllText($lspOut)
    Expect $out '"id": 1' 'lsp initialize'
    Expect $out '"serverInfo"' 'lsp initialize'
    Expect $out '"id": 3' 'lsp completion'
    Expect $out '"id": 4' 'lsp hover'
    Expect $out '"id": 2' 'lsp shutdown'

    Step 'build, build (no-op), run, package, test (standalone mode on a JDK)'
    # The native binary hands these to a JVM with the jars in lib\ next to it and the JDK of
    # JAVA_HOME or PATH (docs/native-image.md).
    $standalone = Join-Path $tmp 'standalone'
    Write-Text (Join-Path $standalone 'ingot.toml') "[package]`nname = `"standalone`"`nmain = `"smoke.Main`"`n`n[dependencies]`n"
    # The program prints its arguments, and says so if it inherited the hand-off's variables.
    # (native-smoke.sh also stops ingot with SIGTERM mid-run; Windows has no such signal.)
    Write-Text (Join-Path $standalone 'src\main\java\smoke\Main.java') @'
package smoke;
public class Main {
    public static void main(String[] a) throws Exception {
        if (a.length == 2 && a[0].equals("sleep")) {
            // Records this process and its parent, then waits to be stopped.
            java.nio.file.Path tmp = java.nio.file.Path.of(a[1] + ".tmp");
            java.nio.file.Files.writeString(tmp, ProcessHandle.current().pid() + " "
                    + ProcessHandle.current().parent().map(ProcessHandle::pid).orElse(0L) + "\n");
            java.nio.file.Files.move(tmp, java.nio.file.Path.of(a[1]), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            Thread.sleep(600_000);
        }
        boolean leaked = System.getenv().keySet().stream().anyMatch(k -> k.toUpperCase().startsWith("INGOT_DELEGATED"));
        System.out.println("standalone " + String.join(",", a) + (leaked ? " leaked INGOT_DELEGATED" : ""));
        System.exit(a.length);
    }
}
'@
    Expect (Ok @('-C', $standalone, 'build')) 'compiled standalone (1 source)' 'build'
    if (-not (Test-Path -LiteralPath (Join-Path $standalone 'build\libs\standalone.jar'))) { Fail 'build wrote no build/libs/standalone.jar' }
    Expect (Ok @('-C', $standalone, 'build', '--locked')) 'standalone is up to date' 'build (no-op)'
    $out = Ingot @('-C', $standalone, 'run', '--', 'a', 'b') 2>$null
    if ($script:code -ne 2) { Fail "run exited with $script:code, expected the program's 2" }
    if ($out -ne 'standalone a,b') { Fail "run printed `"$out`", expected `"standalone a,b`"" }
    # Arguments with spaces and quotes reach the program unchanged (ING-66): no shell, no
    # command-line splitting between the binary, the JVM it starts and the program.
    $out = Ingot @('-C', $standalone, 'run', '--', 'two words', 'say "hi"', 'C:\dir\') 2>$null
    if ($script:code -ne 3) { Fail "run with three arguments exited with $script:code, expected 3" }
    if ($out -ne 'standalone two words,say "hi",C:\dir\') { Fail "run printed `"$out`", expected the arguments unchanged" }
    Expect (Ok @('-C', $standalone, 'package')) 'wrote build/dist/standalone.jar' 'package'
    Expect (Ok @('-C', $standalone, 'test')) 'no tests' 'test'

    Step 'api-diff, release (ING-51, on a JDK like the standalone build)'
    $d = Join-Path $tmp 'released'
    Write-Text (Join-Path $d 'ingot.toml') "[package]`nname = `"released`"`n`n[dependencies]`n"
    Write-Text (Join-Path $d '.gitignore') "build/`n"
    Write-Text (Join-Path $d 'src\main\java\smoke\Api.java') "package smoke;`npublic class Api { public void kept() {} public void dropped() {} }`n"
    $null = Ok @('-C', $d, 'lock')
    G $d @('init', '-q', '-b', 'main')
    G $d @('config', 'user.name', 'smoke')
    G $d @('config', 'user.email', 'smoke@example.com')
    G $d @('add', '-A')
    G $d @('commit', '-qm', 'v1')
    G $d @('tag', '-a', 'v1.0.0', '-m', 'v1.0.0')
    Write-Text (Join-Path $d 'src\main\java\smoke\Api.java') "package smoke;`npublic class Api { public void kept() {} }`n"
    G $d @('commit', '-qam', 'drop a method')
    Expect (Ok @('-C', $d, 'api-diff', 'v1.0.0', 'HEAD')) 'method-removed' 'api-diff'
    Expect (Ok @('-C', $d, 'api-diff', 'v1.0.0', 'HEAD', '--json')) '"schema": "ingot.api-diff/1"' 'api-diff --json'
    $null = Ingot @('-C', $d, 'release', 'minor') 2>$null
    if ($script:code -ne 1) { Fail "release minor after a removal exited with $script:code, expected 1 (refused)" }
    Expect (Ok @('-C', $d, 'release', '--yes')) 'created annotated tag v2.0.0' 'release --yes'

    Step 'ok'
} catch {
    [Console]::Error.WriteLine($_.ToString())
    exit 1
} finally {
    foreach ($n in $saved.Keys) { [Environment]::SetEnvironmentVariable($n, $saved[$n]) }
    Remove-Item -LiteralPath $tmp -Recurse -Force -ErrorAction SilentlyContinue
}
exit 0
