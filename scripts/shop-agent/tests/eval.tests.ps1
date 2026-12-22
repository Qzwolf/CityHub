#requires -Version 7.3
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..')).Path
$evaluator = Join-Path $projectRoot 'scripts\shop-agent\eval.ps1'
$fixturesSource = Join-Path $projectRoot 'src\main\resources\static\shop\agent\fixtures.json'
$testRoot = Join-Path $projectRoot 'scripts\shop-agent\evaluation\results\tests'
$runId = [Guid]::NewGuid().ToString('N').Substring(0, 8)
$testRoot = Join-Path $testRoot $runId
New-Item -ItemType Directory -Path $testRoot | Out-Null
$script:assertions = 0

function Assert-True {
    param([bool]$Condition, [string]$Message)
    $script:assertions++
    if (!$Condition) { throw "ASSERT FAILED: $Message" }
}

function Invoke-Evaluator {
    param([string[]]$Arguments)
    $output = & pwsh -NoProfile -File $evaluator @Arguments 2>&1
    [pscustomobject]@{ ExitCode = $LASTEXITCODE; Output = ($output -join "`n") }
}

function Read-Result {
    param([string]$Directory)
    Get-Content -LiteralPath (Join-Path $Directory 'results.json') -Raw -Encoding UTF8 | ConvertFrom-Json
}

try {
    $sentinel = 'sentinel-token-that-must-never-be-recorded'
    $env:CITYHUB_AGENT_TOKEN = $sentinel
    $normalDir = Join-Path $testRoot 'normal'
    $normal = Invoke-Evaluator @('-Mode', 'Mock', '-OutputDirectory', $normalDir)
    Assert-True ($normal.ExitCode -eq 0) '完整 mock 评测应退出 0'
    $normalResult = Read-Result $normalDir
    Assert-True ($normalResult.summary.passed -eq 12) '12 个案例自动通过'
    Assert-True ($normalResult.summary.failed -eq 0) '正常夹具无失败'
    Assert-True ($normalResult.summary.unreviewed -eq 12) '人工判定默认全部未复核'
    Assert-True ($normalResult.summary.degraded -ge 3) '报告包含降级案例'
    Assert-True (@($normalResult.results | Where-Object outcome -eq 'TIMEOUT').Count -eq 1) '报告包含超时案例'
    foreach ($file in 'results.json', 'results.csv', 'report.md') {
        $path = Join-Path $normalDir $file
        Assert-True (Test-Path -LiteralPath $path) "已生成 $file"
        Assert-True ((Get-Content -LiteralPath $path -Raw) -notmatch [regex]::Escape($sentinel)) "$file 不包含 token"
    }
    Assert-True (!$normalResult.metadata.tokenRecorded) '元数据标记未记录 token'

    $verdictPath = Join-Path $testRoot 'verdicts.json'
    '{"verdicts":{"normal-tea-restaurant":"PASS"}}' |
        Set-Content -LiteralPath $verdictPath -Encoding utf8
    $manualDir = Join-Path $testRoot 'manual'
    $manual = Invoke-Evaluator @('-Mode', 'Mock', '-OutputDirectory', $manualDir,
        '-ManualVerdictsPath', $verdictPath)
    Assert-True ($manual.ExitCode -eq 0) '带合法人工判定的评测应成功'
    $manualResult = Read-Result $manualDir
    $reviewed = $manualResult.results | Where-Object id -eq 'normal-tea-restaurant'
    Assert-True ($reviewed.manualVerdict -eq 'PASS') '显式人工 PASS 被保留'
    Assert-True ($manualResult.summary.unreviewed -eq 11) '只覆盖一条人工判定'

    # 修改临时夹具，模拟服务端把 steps 返回成非数组；评测器必须判为失败并生成失败报告。
    $broken = Get-Content -LiteralPath $fixturesSource -Raw -Encoding UTF8 | ConvertFrom-Json
    $broken.'not-configured'.body.steps = 'not-an-array'
    $brokenPath = Join-Path $testRoot 'broken-fixtures.json'
    $broken | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath $brokenPath -Encoding utf8
    $invalidDir = Join-Path $testRoot 'invalid'
    $invalid = Invoke-Evaluator @('-Mode', 'Mock', '-OutputDirectory', $invalidDir, '-FixturesPath', $brokenPath)
    Assert-True ($invalid.ExitCode -eq 1) '协议错误响应应导致非零退出'
    $invalidResult = Read-Result $invalidDir
    $invalidCase = $invalidResult.results | Where-Object id -eq 'agent-not-configured'
    Assert-True ($invalidCase.autoStatus -eq 'FAIL') '格式错误响应被标记 FAIL'
    Assert-True (($invalidCase.failures -join ';') -match 'steps 必须是数组') '失败原因可复核'
    Assert-True ((Get-Content -LiteralPath (Join-Path $invalidDir 'report.md') -Raw) -match 'steps 必须是数组') 'Markdown 报告保留失败案例'

    # Live 模式缺少 token：工具/模型夹具应跳过，其余需要鉴权的案例应阻塞。
    Remove-Item Env:CITYHUB_AGENT_TOKEN -ErrorAction SilentlyContinue
    $blockedDir = Join-Path $testRoot 'blocked'
    $blocked = Invoke-Evaluator @('-Mode', 'Live', '-BaseUrl', 'http://127.0.0.1:9',
        '-TimeoutSeconds', '1', '-OutputDirectory', $blockedDir)
    Assert-True ($blocked.ExitCode -eq 1) '缺 token 且无法访问服务时报告不冒充通过'
    $blockedResult = Read-Result $blockedDir
    Assert-True ($blockedResult.summary.skipped -eq 2) '实时模式两个故障注入案例被跳过'
    Assert-True ($blockedResult.summary.blocked -eq 9) '九条需 token 的案例被阻塞'
    Assert-True (($blockedResult.results | Where-Object id -eq 'tool-search-failed').executionStatus -eq 'SKIPPED') '工具故障夹具标记跳过'
    Assert-True (($blockedResult.results | Where-Object id -eq 'timeout-degrades').executionStatus -eq 'SKIPPED') '超时夹具标记跳过'
    Assert-True (($blockedResult.results | Where-Object id -eq 'normal-tea-restaurant').executionStatus -eq 'BLOCKED') '缺 token 案例标记阻塞'

    # 提供 token 但连接不可达：记录网络失败，且任何产物均不得泄漏 token。
    $env:CITYHUB_AGENT_TOKEN = $sentinel
    $liveDir = Join-Path $testRoot 'live-network-failure'
    $live = Invoke-Evaluator @('-Mode', 'Live', '-BaseUrl', 'http://127.0.0.1:9',
        '-TimeoutSeconds', '1', '-OutputDirectory', $liveDir)
    Assert-True ($live.ExitCode -eq 1) '连接失败应反映在退出码'
    $liveResult = Read-Result $liveDir
    Assert-True ($liveResult.summary.blocked -eq 0) '提供 token 后不再标记缺 token'
    Assert-True (@($liveResult.results | Where-Object outcome -eq 'NETWORK_ERROR').Count -ge 1) '记录网络错误'
    foreach ($file in 'results.json', 'results.csv', 'report.md') {
        Assert-True ((Get-Content -LiteralPath (Join-Path $liveDir $file) -Raw) -notmatch [regex]::Escape($sentinel)) "$file 在实时失败时也不记录 token"
    }

    Write-Output "PASS evaluator regression tests: $script:assertions assertions"
    Write-Output "Temporary evidence: $testRoot"
} catch {
    Write-Error $_.Exception.Message
    exit 1
} finally {
    Remove-Item Env:CITYHUB_AGENT_TOKEN -ErrorAction SilentlyContinue
}
