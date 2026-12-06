# install.ps1. Installs the native ingot CLI for Windows x64 from a GitHub release, after
# checking the archive against the release's SHA256SUMS. The Windows twin of install.sh (ING-66).
# Runs in Windows PowerShell 5.1 and PowerShell 7, from a file or as a one-liner:
#
#   irm https://raw.githubusercontent.com/romulofebasi/ingot/main/scripts/install.ps1 | iex
#   powershell -ExecutionPolicy Bypass -File scripts\install.ps1
#
# It takes no parameters, so the one-liner works; the environment configures it:
#
#   INGOT_VERSION       the release to install, 1.0.0 or v1.0.0 (default: the latest)
#   INGOT_INSTALL_DIR   where ingot.exe and its lib\ go (default %LOCALAPPDATA%\Programs\ingot)
#   INGOT_REPO          owner/repo to download from (default romulofebasi/ingot)
#   INGOT_BASE_URL      a mirror of the release assets to download from instead of GitHub; it
#                       needs INGOT_VERSION (CI uses it to install the archive it just built).
#                       The mirror is fully trusted: SHA256SUMS comes from it too, so the
#                       checksum only guards against a damaged download. It must be https,
#                       except on 127.0.0.1 or localhost.
#   INGOT_VERIFY_ATTESTATION
#                       1 to also verify the archive's build provenance attestation with
#                       `gh attestation verify` (needs an authenticated gh); the install fails
#                       when gh is missing or the verification fails. 0 or empty: no check;
#                       any other value is an error. The attestation must come from
#                       romulofebasi/ingot's release.yml, so it refuses another INGOT_REPO.
#                       Releases up to v0.12.0 have no attestation, so they fail it.
#
# The install directory holds only Ingot: install.ps1 marks it with a .ingot-install file and
# refuses a directory that has other content and no marker, so it never deletes files it did not
# put there.
#
# While the repository is private, downloads go through an authenticated `gh` CLI; once it is
# public, anonymous downloads are enough. It adds the install directory to the user's PATH
# (HKCU\Environment, keeping every other entry as it is) and never needs administrator rights.
# Ingot needs git and, for `ingot build`, a JDK 25; this script installs neither.

& {
    Set-StrictMode -Version 2.0
    $ErrorActionPreference = 'Stop'
    $ProgressPreference = 'SilentlyContinue' # Windows PowerShell downloads slowly with a progress bar

    function Say([string]$Message) { Write-Host "install: $Message" }

    # A native command whose standard error and exit code are expected: Windows PowerShell turns
    # redirected standard error into terminating errors under 'Stop'.
    function Invoke-Quietly([scriptblock]$Command) {
        $ErrorActionPreference = 'Continue'
        $output = & $Command 2>$null
        return [pscustomobject]@{ Code = $LASTEXITCODE; Output = $output }
    }

    if ([Environment]::OSVersion.Platform -ne [PlatformID]::Win32NT) {
        throw 'install: install.ps1 is for Windows; on macOS and Linux use scripts/install.sh'
    }

    # The machine's architecture, not this process's: an x64 PowerShell on an Arm64 machine
    # reports AMD64 in its own environment.
    $arch = $null
    try {
        $arch = (Get-ItemProperty -Path 'HKLM:\SYSTEM\CurrentControlSet\Control\Session Manager\Environment' -Name PROCESSOR_ARCHITECTURE).PROCESSOR_ARCHITECTURE
    } catch {
        $arch = $null
    }
    if (-not $arch) {
        $arch = if ($env:PROCESSOR_ARCHITEW6432) { $env:PROCESSOR_ARCHITEW6432 } else { $env:PROCESSOR_ARCHITECTURE }
    }
    switch ($arch) {
        'AMD64' { }
        'ARM64' { Say 'this is an Arm64 machine: installing the x64 binary, which Windows runs under emulation' }
        default { throw "install: no native build for the $arch architecture; build from source (README.md)" }
    }

    $repo = if ($env:INGOT_REPO) { $env:INGOT_REPO } else { 'romulofebasi/ingot' }

    # The identity an attestation must have is Ingot's own, never one taken from INGOT_REPO: a
    # fork's release workflow can attest its own archives.
    $attestedRepo = 'romulofebasi/ingot'
    $verify = $false
    switch ("$env:INGOT_VERIFY_ATTESTATION") {
        '1' {
            $verify = $true
            if ($repo -ne $attestedRepo) {
                throw "install: INGOT_VERIFY_ATTESTATION=1 verifies only releases of $attestedRepo, not of INGOT_REPO=$repo"
            }
        }
        { $_ -eq '0' -or $_ -eq '' } { }
        default { throw "install: INGOT_VERIFY_ATTESTATION must be 1, 0 or empty, not '$env:INGOT_VERIFY_ATTESTATION'" }
    }
    $dir = if ($env:INGOT_INSTALL_DIR) { $env:INGOT_INSTALL_DIR } else { Join-Path $env:LOCALAPPDATA 'Programs\ingot' }
    $dir = [IO.Path]::GetFullPath($dir)
    $baseUrl = if ($env:INGOT_BASE_URL) { $env:INGOT_BASE_URL.TrimEnd('/') } else { $null }
    if ($baseUrl) {
        $uri = $null
        if (-not [Uri]::TryCreate($baseUrl, [UriKind]::Absolute, [ref]$uri)) {
            throw "install: INGOT_BASE_URL is not an absolute URL: $baseUrl"
        }
        $loopback = $uri.Host -eq '127.0.0.1' -or $uri.Host -eq 'localhost'
        if (-not ($uri.Scheme -eq 'https' -or ($uri.Scheme -eq 'http' -and $loopback))) {
            throw "install: INGOT_BASE_URL must be https (http only on 127.0.0.1 or localhost): $baseUrl"
        }
    }

    # Never install over a directory that holds something else: the install replaces lib\.
    $marker = Join-Path $dir '.ingot-install'
    if ((Test-Path -LiteralPath $dir) -and -not (Test-Path -LiteralPath $marker)) {
        if (@(Get-ChildItem -LiteralPath $dir -Force).Count -gt 0) {
            throw "install: $dir already holds files that install.ps1 did not put there; choose an empty directory with INGOT_INSTALL_DIR"
        }
    }
    $tag = $env:INGOT_VERSION
    if ($tag -and -not $tag.StartsWith('v')) { $tag = "v$tag" }

    # Windows PowerShell 5.1 on an older .NET may not offer TLS 1.2 by default.
    if ($PSVersionTable.PSVersion.Major -lt 6) {
        [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
    }

    $useGh = $false
    if (-not $baseUrl -and (Get-Command gh -CommandType Application -ErrorAction SilentlyContinue)) {
        $useGh = (Invoke-Quietly { gh auth status }).Code -eq 0
    }

    if (-not $tag) {
        if ($baseUrl) {
            throw 'install: INGOT_BASE_URL needs INGOT_VERSION'
        }
        if ($useGh) {
            $r = Invoke-Quietly { gh release view -R $repo --json tagName -q .tagName }
            if ($r.Code -eq 0) { $tag = "$($r.Output)".Trim() }
        } else {
            try {
                $tag = (Invoke-RestMethod -UseBasicParsing -Uri "https://api.github.com/repos/$repo/releases/latest").tag_name
            } catch {
                $tag = $null
            }
        }
        if (-not $tag) {
            throw "install: cannot find the latest release of $repo (while it is private, authenticate the GitHub CLI: gh auth login)"
        }
    }
    $version = $tag.Substring(1)
    $name = "ingot-$version-windows-x64"
    $archive = "$name.zip"

    $tmp = Join-Path ([IO.Path]::GetTempPath()) ('ingot-install-' + [Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $tmp | Out-Null
    try {
        Say "downloading $archive from $(if ($baseUrl) { $baseUrl } else { "$repo $tag" })"
        if ($useGh) {
            $r = Invoke-Quietly { gh release download $tag -R $repo -D $tmp -p $archive -p SHA256SUMS }
            if ($r.Code -ne 0) { throw "install: gh release download $tag failed for $repo (exit code $($r.Code))" }
        } else {
            $from = if ($baseUrl) { $baseUrl } else { "https://github.com/$repo/releases/download/$tag" }
            try {
                Invoke-WebRequest -UseBasicParsing -Uri "$from/$archive" -OutFile (Join-Path $tmp $archive)
                Invoke-WebRequest -UseBasicParsing -Uri "$from/SHA256SUMS" -OutFile (Join-Path $tmp 'SHA256SUMS')
            } catch {
                throw "install: cannot download $from/$archive ($($_.Exception.Message)). While the repository is private, authenticate the GitHub CLI: gh auth login"
            }
        }

        $expected = $null
        foreach ($line in Get-Content -LiteralPath (Join-Path $tmp 'SHA256SUMS')) {
            if ($line -match '^([0-9a-fA-F]{64}) [ *](.+)$' -and $Matches[2].Trim() -eq $archive) {
                $expected = $Matches[1].ToLowerInvariant()
            }
        }
        if (-not $expected) { throw "install: SHA256SUMS lists no $archive" }
        $actual = (Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $tmp $archive)).Hash.ToLowerInvariant()
        if ($actual -ne $expected) { throw "install: checksum mismatch for ${archive}: expected $expected, got $actual" }
        Say "verified $archive against SHA256SUMS"

        # Opt-in, and then fail closed: built by the repository's release workflow, from the tag.
        # The attestation comes from GitHub by the archive's digest, so it also covers a mirror.
        if ($verify) {
            if (-not (Get-Command gh -CommandType Application -ErrorAction SilentlyContinue)) {
                throw 'install: INGOT_VERIFY_ATTESTATION=1 needs the GitHub CLI (gh) on PATH'
            }
            & gh attestation verify (Join-Path $tmp $archive) --repo $attestedRepo `
                --signer-workflow "$attestedRepo/.github/workflows/release.yml" --source-ref "refs/tags/$tag" `
                --deny-self-hosted-runners
            if ($LASTEXITCODE -ne 0) {
                throw "install: the build provenance attestation of $archive did not verify (exit code $LASTEXITCODE); nothing was installed"
            }
            Say "verified the build provenance attestation of $archive"
        }

        $extracted = Join-Path $tmp 'x'
        Expand-Archive -LiteralPath (Join-Path $tmp $archive) -DestinationPath $extracted
        $source = Join-Path $extracted $name
        if (-not (Test-Path -LiteralPath (Join-Path $source 'ingot.exe') -PathType Leaf)) {
            throw "install: $archive holds no $name\ingot.exe"
        }

        # ingot.exe and, next to it, lib\ with the JVM jars of the standalone build commands
        # (ING-16), as the archive lays them out. A running ingot (an IDE's language server)
        # keeps ingot.exe open, and Windows then refuses to replace it.
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
        try {
            [IO.File]::WriteAllText($marker, "Installed by scripts/install.ps1; the directory holds only Ingot.`r`n")
            foreach ($old in 'ingot.exe', 'lib') {
                $p = Join-Path $dir $old
                if (Test-Path -LiteralPath $p) { Remove-Item -LiteralPath $p -Recurse -Force }
            }
            Copy-Item -LiteralPath (Join-Path $source 'ingot.exe') -Destination $dir
            if (Test-Path -LiteralPath (Join-Path $source 'lib') -PathType Container) {
                Copy-Item -LiteralPath (Join-Path $source 'lib') -Destination $dir -Recurse
            }
        } catch {
            throw "install: cannot write to $dir ($($_.Exception.Message)). If ingot is running (an IDE's language server), stop it and run the installer again"
        }
    } finally {
        Remove-Item -LiteralPath $tmp -Recurse -Force -ErrorAction SilentlyContinue
    }

    # The user's PATH, read and written raw: REG_EXPAND_SZ and %VARIABLES% stay as they are,
    # and every other entry is kept in its order.
    $same = { param($a, $b) [Environment]::ExpandEnvironmentVariables($a).TrimEnd('\') -ieq $b.TrimEnd('\') }
    # CreateSubKey opens the key for writing, and creates it on a profile that lacks it.
    $key = [Microsoft.Win32.Registry]::CurrentUser.CreateSubKey('Environment')
    try {
        $hasPath = $key.GetValueNames() -contains 'Path'
        $userPath = if ($hasPath) { [string]$key.GetValue('Path', '', [Microsoft.Win32.RegistryValueOptions]::DoNotExpandEnvironmentNames) } else { '' }
        $kind = if ($hasPath) { $key.GetValueKind('Path') } else { [Microsoft.Win32.RegistryValueKind]::ExpandString }
        $present = $false
        foreach ($entry in $userPath.Split(';')) {
            if ($entry -and (& $same $entry $dir)) { $present = $true }
        }
        if ($present) {
            Say "$dir is already on your user PATH"
        } else {
            $updated = if ($userPath.TrimEnd(';')) { $userPath.TrimEnd(';') + ';' + $dir } else { $dir }
            $key.SetValue('Path', $updated, $kind)
            Say "added $dir to your user PATH (HKCU\Environment); new terminals will find ingot"
            # Tell running programs (Explorer, new terminals) that the environment changed.
            try {
                if (-not ('IngotInstall.Environment' -as [type])) {
                    Add-Type -Namespace IngotInstall -Name Environment -MemberDefinition @'
[DllImport("user32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
public static extern IntPtr SendMessageTimeout(IntPtr hWnd, uint Msg, UIntPtr wParam, string lParam, uint fuFlags, uint uTimeout, out UIntPtr lpdwResult);
'@
                }
                $result = [UIntPtr]::Zero
                [void][IngotInstall.Environment]::SendMessageTimeout([IntPtr]0xffff, 0x1A, [UIntPtr]::Zero, 'Environment', 2, 5000, [ref]$result)
            } catch {
                Say 'open a new terminal to pick up the new PATH'
            }
        }
    } finally {
        $key.Close()
    }
    # This session too, so ingot works right away.
    $inSession = $false
    foreach ($entry in $env:Path.Split(';')) {
        if ($entry -and (& $same $entry $dir)) { $inSession = $true }
    }
    if (-not $inSession) { $env:Path = $dir + ';' + $env:Path }

    $exe = Join-Path $dir 'ingot.exe'
    $printed = & $exe --version
    if ($LASTEXITCODE -ne 0) { throw "install: $exe --version exited with $LASTEXITCODE" }
    Say "$printed installed to $exe"
}
