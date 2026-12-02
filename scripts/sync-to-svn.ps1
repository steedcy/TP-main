<#
.SYNOPSIS
    从 Git 受控提交（默认 HEAD 或指定标签）导出纯净程序代码，镜像同步到独立的公司 SVN 工作区并处理增删与提交。
.DESCRIPTION
    1. 仅通过 `git archive` 导出受 Git 跟踪的程序代码，天然排除 target/、node_modules/、dist/、.local-test/、outputs/、.env、user.md 等本地产物。
    2. 默认仅同步程序代码目录：backend/、frontend/、simulator/（符合“SVN只需提交程序代码即可”的边界要求）。
    3. 自动处理 SVN 新增（? -> svn add）与删除（! -> svn delete），支持 -DryRun 预览与 -AutoCommit 自动提交。
.EXAMPLE
    # 仅同步并预览 SVN 状态（不自动 svn commit）
    .\scripts\sync-to-svn.ps1 -SvnDir "C:\svn\airport-ai" -GitRef "v1.5.1"

    # 预览将同步的差异（不修改 SVN 工作区）
    .\scripts\sync-to-svn.ps1 -SvnDir "C:\svn\airport-ai" -DryRun

    # 一键同步并自动提交到公司 SVN
    .\scripts\sync-to-svn.ps1 -SvnDir "C:\svn\airport-ai" -GitRef "v1.5.1" -AutoCommit -CommitMessage "release(v1.5.1): 30台上限与PI-008功能更新"
#>
param(
    [string]$SvnDir = $env:TIP_SVN_DIR,
    [string]$GitRef = "HEAD",
    [switch]$IncludeDeployFiles,
    [switch]$AutoCommit,
    [string]$CommitMessage = "",
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"
$RepoRoot = (Split-Path -Parent $PSScriptRoot)

if (-not $SvnDir) {
    throw "请通过 -SvnDir <公司SVN工作区路径> 或环境变量 TIP_SVN_DIR 指定独立 SVN 检出目录。"
}

$SvnDirResolved = (Resolve-Path -LiteralPath $SvnDir -ErrorAction Stop).Path
if ($SvnDirResolved.StartsWith($RepoRoot, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "安全拦截：SVN 工作区 ($SvnDirResolved) 不得位于 Git 仓库 ($RepoRoot) 内部，请使用独立检出目录。"
}
if (-not (Test-Path (Join-Path $SvnDirResolved ".svn"))) {
    throw "目标目录不是有效的 SVN 工作区（缺少 .svn 目录）：$SvnDirResolved"
}

foreach ($cmd in @("git", "svn", "tar")) {
    if (-not (Get-Command $cmd -ErrorAction SilentlyContinue)) {
        throw "未找到必需命令: $cmd，请先确保其已加入 PATH。"
    }
}

Push-Location $RepoRoot
try {
    $ShortSha = (& git rev-parse --short $GitRef).Trim()
    if ($LASTEXITCODE -ne 0 -or -not $ShortSha) {
        throw "无法解析 Git 引用: $GitRef"
    }
    $Dirty = & git status --porcelain
    if ($Dirty -and $GitRef -eq "HEAD") {
        Write-Warning "当前 Git 工作区存在未提交改动；git archive 仅导出已提交至 $GitRef ($ShortSha) 的内容。"
    }

    $ExportPaths = @("backend", "frontend", "simulator")
    if ($IncludeDeployFiles) {
        $ExportPaths += @("docker", "scripts", "docker-compose.yml", ".env.docker.example", ".dockerignore", "README.md")
    }

    $TempDir = Join-Path ([System.IO.Path]::GetTempPath()) ("tip-svn-sync-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
    $TempTar = "$TempDir.tar"
    New-Item -ItemType Directory -Force -Path $TempDir | Out-Null

    try {
        Write-Host "[1/4] 从 Git ($GitRef / $ShortSha) 导出纯净代码: $($ExportPaths -join ', ')..." -ForegroundColor Cyan
        & git archive --format=tar -o $TempTar $GitRef -- $ExportPaths
        if ($LASTEXITCODE -ne 0) { throw "git archive 导出失败" }

        & tar -xf $TempTar -C $TempDir
        if ($LASTEXITCODE -ne 0) { throw "tar 解压导出包失败" }

        Write-Host "[2/4] 镜像同步至 SVN 工作区: $SvnDirResolved ..." -ForegroundColor Cyan
        foreach ($item in $ExportPaths) {
            $SrcItem = Join-Path $TempDir $item
            $DstItem = Join-Path $SvnDirResolved $item
            if (Test-Path $SrcItem -PathType Container) {
                $RoboArgs = @($SrcItem, $DstItem, "/MIR", "/XD", ".svn", "/NFL", "/NDL", "/NJH", "/NJS", "/NP")
                if ($DryRun) { $RoboArgs += "/L" }
                & robocopy @RoboArgs | Out-Null
                if ($LASTEXITCODE -ge 8) {
                    throw "robocopy 同步目录失败 ($item), exit=$LASTEXITCODE"
                }
            } elseif (Test-Path $SrcItem -PathType Leaf) {
                if ($DryRun) {
                    Write-Host "  [DryRun] 将复制文件: $item" -ForegroundColor Gray
                } else {
                    Copy-Item -LiteralPath $SrcItem -Destination $DstItem -Force
                }
            }
        }

        if ($DryRun) {
            Write-Host "[3/4] DryRun 模式：未实际写入 SVN 工作区。" -ForegroundColor Yellow
            return
        }

        Write-Host "[3/4] 检查 SVN 变更并处理新增/删除..." -ForegroundColor Cyan
        Push-Location $SvnDirResolved
        try {
            $StatusLines = & svn status
            foreach ($line in $StatusLines) {
                if ([string]::IsNullOrWhiteSpace($line) -or $line.Length -lt 8) { continue }
                $flag = $line.Substring(0, 1)
                $relPath = $line.Substring(8).Trim()
                if ($flag -eq "?") {
                    & svn add --force $relPath | Out-Null
                } elseif ($flag -eq "!") {
                    & svn delete $relPath | Out-Null
                }
            }

            Write-Host "`n当前 SVN 待提交状态：" -ForegroundColor Cyan
            & svn status

            $FinalStatus = & svn status
            if (-not $FinalStatus) {
                Write-Host "`n[4/4] SVN 工作区无任何代码差异，无需提交。" -ForegroundColor Green
                return
            }

            if ($AutoCommit) {
                $Msg = if ($CommitMessage) { $CommitMessage } else { "chore(release): sync $GitRef ($ShortSha) source code" }
                Write-Host "`n[4/4] 正在提交至公司 SVN..." -ForegroundColor Cyan
                & svn commit -m $Msg
                if ($LASTEXITCODE -ne 0) { throw "svn commit 失败" }
                Write-Host "SVN 提交完成 ($GitRef / $ShortSha)。" -ForegroundColor Green
            } else {
                Write-Host "`n[4/4] 已完成镜像与增删标记。请核对上方 svn status 后执行：" -ForegroundColor Yellow
                $SuggestMsg = if ($CommitMessage) { $CommitMessage } else { "chore(release): sync $GitRef ($ShortSha) source code" }
                Write-Host "  svn commit `"$SvnDirResolved`" -m `"$SuggestMsg`""
            }
        } finally {
            Pop-Location
        }
    } finally {
        Remove-Item $TempDir -Recurse -Force -ErrorAction SilentlyContinue
        Remove-Item $TempTar -Force -ErrorAction SilentlyContinue
    }
} finally {
    Pop-Location
}
