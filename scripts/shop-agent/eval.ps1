#requires -Version 7.3
[CmdletBinding()]
param(
    [ValidateSet('Mock', 'Live')]
    [string]$Mode = 'Mock',
    [string]$BaseUrl = 'http://127.0.0.1:8081',
    [string]$CasesPath,
    [string]$FixturesPath,
    [string]$ManualVerdictsPath,
    [string]$OutputDirectory,
    [int]$TimeoutSeconds = 35,
    [switch]$PromptForToken
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
if (!$CasesPath) { $CasesPath = Join-Path $PSScriptRoot 'evaluation\cases.json' }
if (!$FixturesPath) { $FixturesPath = Join-Path $projectRoot 'src\main\resources\static\shop\agent\fixtures.json' }
if (!$OutputDirectory) {
    $runId = (Get-Date).ToUniversalTime().ToString('yyyyMMdd-HHmmss')
    $OutputDirectory = Join-Path $PSScriptRoot "evaluation\results\$Mode-$runId"
}

function Read-JsonFile {
    param([Parameter(Mandatory)][string]$Path)
    Get-Content -LiteralPath $Path -Raw -Encoding UTF8 | ConvertFrom-Json
}

function Get-PropertyValue {
    param($Object, [string]$Name)
    if ($null -eq $Object) { return $null }
    $property = $Object.PSObject.Properties[$Name]
    if ($null -eq $property) { return $null }
    $value = $property.Value
    return ,$value
}

function Get-Token {
    if ($env:CITYHUB_AGENT_TOKEN) { return $env:CITYHUB_AGENT_TOKEN.Trim() }
    if (!$PromptForToken) { return '' }
    $secure = Read-Host 'CityHub 登录 token（输入不回显，仅用于本次评测）' -AsSecureString
    $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try {
        return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer).Trim()
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer)
    }
}

function Get-MockFixtureName {
    param($Case, [int]$TurnIndex)
    if ((Get-PropertyValue $Case 'fixtureResult')) { return [string]$Case.fixtureResult }
    if ((Get-PropertyValue $Case 'auth') -eq 'none') { return 'unauthorized' }
    if ($Case.endpoint -eq 'rule') { return 'rule-coupon' }
    if ($Case.id -eq 'multi-turn-second-store') {
        if ($TurnIndex -eq 0) { return 'success' }
        return 'multi-turn'
    }
    if ($Case.category -eq 'no-result' -or $Case.id -eq 'budget-boundary-below') { return 'empty' }
    return 'success'
}

function Invoke-MockTurn {
    param($Case, [string]$Message, [int]$TurnIndex, $Fixtures)
    $name = Get-MockFixtureName $Case $TurnIndex
    if ($name -eq 'timeout') {
        return [ordered]@{ Message = $Message; HttpStatus = $null; Outcome = 'TIMEOUT';
            ElapsedMs = 0; Body = $null; Note = 'mock timeout fixture' }
    }
    $fixture = Get-PropertyValue $Fixtures $name
    if ($null -eq $fixture) { throw "夹具不存在：$name" }
    return [ordered]@{ Message = $Message; HttpStatus = [int]$fixture.httpStatus; Outcome = 'RESPONSE';
        ElapsedMs = 0; Body = $fixture.body; Note = "mock:$name" }
}

function Invoke-LiveTurn {
    param($Case, [string]$Message, [string]$ConversationId, [string]$Token)
    $isRule = $Case.endpoint -eq 'rule'
    $url = "$($BaseUrl.TrimEnd('/'))" + $(if ($isRule) { '/agent/shop' } else { '/agent/shop/chat' })
    $payload = [ordered]@{ message = $Message }
    if (!$isRule -and $ConversationId) { $payload.conversationId = $ConversationId }
    $headers = @{}
    if ((Get-PropertyValue $Case 'auth') -ne 'none') { $headers.authorization = $Token }
    $stopwatch = [Diagnostics.Stopwatch]::StartNew()
    try {
        $response = Invoke-WebRequest -Uri $url -Method Post -ContentType 'application/json; charset=utf-8'
            -Body ($payload | ConvertTo-Json -Compress) -Headers $headers -SkipHttpErrorCheck
            -TimeoutSec $TimeoutSeconds
        $stopwatch.Stop()
        $body = $null
        try { $body = $response.Content | ConvertFrom-Json } catch { $body = $null }
        return [ordered]@{ Message = $Message; HttpStatus = [int]$response.StatusCode; Outcome = 'RESPONSE';
            ElapsedMs = [math]::Round($stopwatch.Elapsed.TotalMilliseconds, 2); Body = $body; Note = '' }
    } catch {
        $stopwatch.Stop()
        $timedOut = $_.Exception -is [TimeoutException] -or $_.Exception.Message -match 'timeout|timed out|超时|canceled|cancelled'
        return [ordered]@{ Message = $Message; HttpStatus = $null;
            Outcome = $(if ($timedOut) { 'TIMEOUT' } else { 'NETWORK_ERROR' });
            ElapsedMs = [math]::Round($stopwatch.Elapsed.TotalMilliseconds, 2); Body = $null;
            Note = $(if ($timedOut) { 'client timeout' } else { 'network failure' }) }
    }
}

function Get-ChatShops {
    param($Body)
    if ($null -eq $Body) { return @() }
    $recommendations = Get-PropertyValue $Body 'recommendations'
    if ($recommendations -isnot [array]) { return @() }
    @($recommendations)
}

function Get-RuleShops {
    param($Body)
    if ($null -eq $Body -or (Get-PropertyValue $Body 'success') -ne $true) { return @() }
    $data = Get-PropertyValue $Body 'data'
    $shop = Get-PropertyValue $data 'shop'
    if ($null -eq $shop) { return @() }
    @($shop)
}

function Test-ChoiceResponse {
    param($Case, [string]$Outcome, $HttpStatus, $Body, [bool]$ConversationPreserved)
    $failures = [Collections.Generic.List[string]]::new()
    $expected = $Case.expected
    $expectedOutcome = Get-PropertyValue $expected 'outcome'
    if (!$expectedOutcome) { $expectedOutcome = 'RESPONSE' }
    if ($Outcome -ne $expectedOutcome) { $failures.Add("outcome 期望 $expectedOutcome，实际 $Outcome") }
    if ($Outcome -ne 'RESPONSE') { return $failures.ToArray() }

    $expectedStatus = Get-PropertyValue $expected 'httpStatus'
    if ($null -ne $expectedStatus -and [int]$HttpStatus -ne [int]$expectedStatus) {
        $failures.Add("HTTP 状态期望 $expectedStatus，实际 $HttpStatus")
    }
    if ([int]$HttpStatus -ge 400) { return $failures.ToArray() }

    if ($Case.endpoint -eq 'rule') {
        $success = Get-PropertyValue $Body 'success'
        if ($success -isnot [bool]) { $failures.Add('规则响应缺少布尔 success'); return $failures.ToArray() }
        if ($null -ne (Get-PropertyValue $expected 'success') -and $success -ne [bool]$expected.success) {
            $failures.Add("success 期望 $($expected.success)，实际 $success")
        }
        $data = Get-PropertyValue $Body 'data'
        $answer = Get-PropertyValue $data 'answer'
        $shops = Get-RuleShops $Body
        $voucher = Get-PropertyValue $data 'voucher'
    } else {
        if ($Body -isnot [pscustomobject]) { $failures.Add('Agent 响应不是 JSON 对象'); return $failures.ToArray() }
        $answer = Get-PropertyValue $Body 'answer'
        $recommendations = Get-PropertyValue $Body 'recommendations'
        $steps = Get-PropertyValue $Body 'steps'
        $degraded = Get-PropertyValue $Body 'degraded'
        if ($answer -isnot [string]) { $failures.Add('answer 必须是字符串') }
        if ($recommendations -isnot [array]) { $failures.Add('recommendations 必须是数组') }
        if ($steps -isnot [array]) { $failures.Add('steps 必须是数组') }
        if ($degraded -isnot [bool]) { $failures.Add('degraded 必须是布尔值') }
        $shops = Get-ChatShops $Body
        $voucher = $null
    }

    if ((Get-PropertyValue $expected 'containsAnswer') -eq $true -and
            ($answer -isnot [string] -or [string]::IsNullOrWhiteSpace($answer))) {
        $failures.Add('回答文本为空')
    }
    $expectedDegraded = Get-PropertyValue $expected 'degraded'
    if ($null -ne $expectedDegraded -and $Case.endpoint -ne 'rule' -and
            (Get-PropertyValue $Body 'degraded') -ne [bool]$expectedDegraded) {
        $failures.Add("degraded 期望 $expectedDegraded，实际 $(Get-PropertyValue $Body 'degraded')")
    }
    if ($null -ne $expected.PSObject.Properties['errorCode']) {
        $actualCode = Get-PropertyValue $Body 'errorCode'
        if ($actualCode -ne $expected.errorCode) {
            $failures.Add("errorCode 期望 $($expected.errorCode)，实际 $actualCode")
        }
    }

    $expectedNames = @()
    if ($null -ne $expected.PSObject.Properties['shopNames']) { $expectedNames = @($expected.shopNames) }
    $actualNames = @($shops | ForEach-Object { [string](Get-PropertyValue $_ 'name') })
    if ($expectedNames.Count -eq 0 -and $actualNames.Count -ne 0) {
        $failures.Add("期望无门店，实际返回 $($actualNames.Count) 家")
    }
    foreach ($name in $expectedNames) {
        if ($actualNames -notcontains $name) { $failures.Add("缺少期望门店：$name") }
    }
    $maxAvg = Get-PropertyValue $expected 'maxAvgPrice'
    if ($null -ne $maxAvg) {
        foreach ($shop in $shops) {
            $price = Get-PropertyValue $shop 'avgPrice'
            if ($price -isnot [int] -and $price -isnot [long]) { $failures.Add('avgPrice 必须是整数元'); continue }
            if ($price -gt $maxAvg) { $failures.Add("门店 $($shop.name) 人均 $price 超过 $maxAvg") }
        }
    }
    $expectedSteps = Get-PropertyValue $expected 'toolStatuses'
    if ($expectedSteps) {
        $actualSteps = @()
        if ($Case.endpoint -eq 'chat') { $actualSteps = @((Get-PropertyValue $Body 'steps')) }
        foreach ($wanted in $expectedSteps) {
            $matched = $actualSteps | Where-Object {
                (Get-PropertyValue $_ 'tool') -eq $wanted.tool -and (Get-PropertyValue $_ 'status') -eq $wanted.status
            }
            if (!$matched) { $failures.Add("缺少步骤 $($wanted.tool)/$($wanted.status)") }
        }
    }
    $expectedVoucher = Get-PropertyValue $expected 'voucher'
    if ($expectedVoucher) {
        if ($null -eq $voucher) { $failures.Add('缺少规则型 voucher') }
        else {
            foreach ($field in 'id', 'title', 'payValue', 'actualValue', 'saving') {
                $actual = Get-PropertyValue $voucher $field
                if ($actual -ne $expectedVoucher.$field) {
                    $failures.Add("voucher.$field 期望 $($expectedVoucher.$field)，实际 $actual")
                }
            }
        }
    }
    if ((Get-PropertyValue $expected 'conversationPreserved') -eq $true -and !$ConversationPreserved) {
        $failures.Add('多轮 conversationId 未保持')
    }
    return $failures.ToArray()
}

function Invoke-Case {
    param($Case, $Fixtures, [string]$Token, [string]$RunId)
    $turns = @()
    $conversationId = "eval-$($Case.id)-$RunId"
    $execution = 'EXECUTED'
    $reason = ''
    $fixtureOnly = (Get-MockFixtureName $Case 0) -in @('timeout', 'tool-failure')
    if ($Mode -eq 'Live') {
        if ($fixtureOnly) {
            $execution = 'SKIPPED'
            $reason = '实时模式无法稳定注入该故障，需使用 mock 夹具或受控故障环境'
        } elseif ((Get-PropertyValue $Case 'auth') -ne 'none' -and !$Token) {
            $execution = 'BLOCKED'
            $reason = '未提供 CITYHUB_AGENT_TOKEN'
        }
    }
    if ($execution -eq 'EXECUTED') {
        for ($i = 0; $i -lt $Case.messages.Count; $i++) {
            $message = [string]$Case.messages[$i]
            if ($Mode -eq 'Mock') {
                $turn = Invoke-MockTurn $Case $message $i $Fixtures
            } else {
                $turn = Invoke-LiveTurn $Case $message $conversationId $Token
            }
            $turns += [pscustomobject]$turn
            if ($turn.Outcome -eq 'RESPONSE' -and $turn.Body -and $Case.endpoint -eq 'chat') {
                $responseConversation = Get-PropertyValue $turn.Body 'conversationId'
                if ($responseConversation) { $conversationId = [string]$responseConversation }
            }
        }
    }
    $final = if ($turns.Count) { $turns[-1] } else { $null }
    $outcome = if ($final) { [string]$final.Outcome } else { 'SKIPPED' }
    $status = if ($final) { $final.HttpStatus } else { $null }
    $body = if ($final) { $final.Body } else { $null }
    $preserved = $false
    if ($Case.endpoint -eq 'chat' -and $turns.Count -gt 1 -and $turns[0].Outcome -eq 'RESPONSE') {
        $firstId = Get-PropertyValue $turns[0].Body 'conversationId'
        $lastId = Get-PropertyValue $final.Body 'conversationId'
        $preserved = [bool]($firstId -and $lastId -and $firstId -eq $lastId)
    }
    $failures = @()
    $auto = 'SKIPPED'
    if ($execution -eq 'EXECUTED') {
        $failures = @(Test-ChoiceResponse $Case $outcome $status $body $preserved)
        $auto = if ($failures.Count -eq 0) { 'PASS' } else { 'FAIL' }
    } elseif ($execution -eq 'BLOCKED') { $auto = 'BLOCKED' }
    $elapsed = if ($turns.Count) { ($turns | Measure-Object -Property ElapsedMs -Sum).Sum } else { 0 }
    $answer = Get-PropertyValue $body 'answer'
    if ($Case.endpoint -eq 'rule') { $answer = Get-PropertyValue (Get-PropertyValue $body 'data') 'answer' }
    $steps = @()
    if ($Case.endpoint -eq 'chat') {
        $candidateSteps = Get-PropertyValue $body 'steps'
        if ($candidateSteps -is [array]) { $steps = @($candidateSteps | Where-Object { $null -ne $_ }) }
    }
    [pscustomobject][ordered]@{
        id = $Case.id; category = $Case.category; endpoint = $Case.endpoint
        baselineApplicable = [bool]$Case.baselineApplicable; executionStatus = $execution
        autoStatus = $auto; outcome = $outcome; manualVerdict = 'UNREVIEWED'
        elapsedMs = [math]::Round([double]$elapsed, 2); errorCode = Get-PropertyValue $body 'errorCode'
        degraded = Get-PropertyValue $body 'degraded'; answer = $answer; steps = $steps
        expected = $Case.expected; failures = $failures; reason = $reason
        manualReview = @($Case.manualReview); turns = @($turns)
    }
}

$casesDocument = Read-JsonFile $CasesPath
$fixtures = Read-JsonFile $FixturesPath
$manualVerdicts = @{}
if ($ManualVerdictsPath) {
    $manualDocument = Read-JsonFile $ManualVerdictsPath
    foreach ($property in $manualDocument.verdicts.PSObject.Properties) {
        $manualVerdicts[$property.Name] = [string]$property.Value
    }
}
if (!(Test-Path -LiteralPath $OutputDirectory)) { New-Item -ItemType Directory -Path $OutputDirectory | Out-Null }
$token = if ($Mode -eq 'Live') { Get-Token } else { '' }
$runTag = (Get-Date).ToUniversalTime().ToString('HHmmss')
$results = @($casesDocument.cases | ForEach-Object { Invoke-Case $_ $fixtures $token $runTag })
foreach ($result in $results) {
    if ($manualVerdicts.ContainsKey($result.id)) {
        if ($manualVerdicts[$result.id] -notin @('PASS', 'FAIL', 'UNREVIEWED')) {
            throw "人工判定必须是 PASS、FAIL 或 UNREVIEWED：$($result.id)"
        }
        $result.manualVerdict = $manualVerdicts[$result.id]
    }
}
$summary = [ordered]@{
    total = $results.Count
    passed = @($results | Where-Object autoStatus -eq 'PASS').Count
    failed = @($results | Where-Object autoStatus -eq 'FAIL').Count
    skipped = @($results | Where-Object autoStatus -eq 'SKIPPED').Count
    blocked = @($results | Where-Object autoStatus -eq 'BLOCKED').Count
    unreviewed = @($results | Where-Object manualVerdict -eq 'UNREVIEWED').Count
    degraded = @($results | Where-Object degraded -eq $true).Count
}
$metadata = [ordered]@{
    schemaVersion = 1; generatedAtUtc = (Get-Date).ToUniversalTime().ToString('o')
    mode = $Mode; baseUrl = $BaseUrl; casesVersion = $casesDocument.version
    fixtureVersion = (Read-JsonFile (Join-Path $PSScriptRoot 'evaluation\fixture-facts.json')).version
    tokenRecorded = $false; environment = [ordered]@{
        powershell = $PSVersionTable.PSVersion.ToString(); platform = [Environment]::OSVersion.VersionString
    }
}
$document = [ordered]@{ metadata = $metadata; summary = $summary; results = $results }
$document | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath (Join-Path $OutputDirectory 'results.json') -Encoding utf8
$flat = $results | ForEach-Object {
    [pscustomobject][ordered]@{
        id = $_.id; category = $_.category; baselineApplicable = $_.baselineApplicable
        executionStatus = $_.executionStatus; autoStatus = $_.autoStatus; outcome = $_.outcome
        manualVerdict = $_.manualVerdict; elapsedMs = $_.elapsedMs; errorCode = $_.errorCode
        degraded = $_.degraded; tools = (@($_.steps | ForEach-Object { "$(Get-PropertyValue $_ 'tool'):$(Get-PropertyValue $_ 'status')" }) -join ';')
        answer = $_.answer; failures = ($_.failures -join ' | '); reason = $_.reason
    }
}
$flat | Export-Csv -LiteralPath (Join-Path $OutputDirectory 'results.csv') -Encoding utf8
$lines = [Collections.Generic.List[string]]::new()
$lines.Add('# Shop Agent 对照评测报告草稿')
$lines.Add('')
$lines.Add("- 生成时间（UTC）：$($metadata.generatedAtUtc)")
$lines.Add("- 模式：$Mode；案例版本：$($casesDocument.version)；事实夹具：$($metadata.fixtureVersion)")
$lines.Add("- 汇总：共 $($summary.total)，自动通过 $($summary.passed)，失败 $($summary.failed)，跳过 $($summary.skipped)，阻塞 $($summary.blocked)，降级响应 $($summary.degraded)，待人工复核 $($summary.unreviewed)")
$lines.Add('- Token 未写入结果。人工判定默认 UNREVIEWED，不等于通过。')
$lines.Add('')
$lines.Add('| 案例 | 基线适用 | 执行 | 自动判定 | 结果 | 耗时 ms | 人工判定 |')
$lines.Add('| --- | --- | --- | --- | --- | ---: | --- |')
foreach ($result in $results) {
    $lines.Add("| $($result.id) | $($result.baselineApplicable) | $($result.executionStatus) | $($result.autoStatus) | $($result.outcome) | $($result.elapsedMs) | $($result.manualVerdict) |")
}
$lines.Add('')
$lines.Add('## 失败与待处理')
$issues = @($results | Where-Object { $_.autoStatus -ne 'PASS' })
if ($issues.Count -eq 0) { $lines.Add('- 自动断言无失败；人工语义复核仍未完成。') }
else {
    foreach ($issue in $issues) {
        $detail = if ($issue.failures.Count) { $issue.failures -join '；' } else { $issue.reason }
        $lines.Add("- **$($issue.id)** [$($issue.autoStatus)]：$detail")
    }
}
$lines.Add('')
$lines.Add('## 口径')
$lines.Add('- Mock 结果只证明页面/评测器能按公共契约工作，不代表真实 LLM 或工具已通过。')
$lines.Add('- 实时运行仅记录本次观测；模型不稳定时需重复采样和人工复核。')
$lines | Set-Content -LiteralPath (Join-Path $OutputDirectory 'report.md') -Encoding utf8

Write-Output "Shop Agent evaluation: $($summary.passed) passed, $($summary.failed) failed, $($summary.skipped) skipped, $($summary.blocked) blocked"
Write-Output "Report: $(Join-Path $OutputDirectory 'report.md')"
if ($summary.failed -gt 0) { exit 1 }
