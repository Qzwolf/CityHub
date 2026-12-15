#requires -Version 7.3
param(
    [string]$BaseUrl = 'http://127.0.0.1:8081',
    [switch]$WaitForTimeout,
    [string]$AdminToken = $env:CITYHUB_ADMIN_TOKEN
)

$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')

function Invoke-CityHub {
    param([string]$Path, [string]$Method = 'Get', [hashtable]$Body, [string]$Token, [hashtable]$Headers)

    $options = @{ Uri = "$BaseUrl$Path"; Method = $Method; TimeoutSec = 8 }
    if ($Body) {
        $options.ContentType = 'application/json'
        $options.Body = $Body | ConvertTo-Json -Compress
    }
    if ($Token -or $Headers) {
        $options.Headers = @{}
        if ($Headers) { $Headers.GetEnumerator() | ForEach-Object { $options.Headers[$_.Key] = $_.Value } }
        if ($Token) { $options.Headers.authorization = $Token }
    }
    Invoke-RestMethod @options
}

function Get-DemoToken {
    param([string]$Phone)

    $issued = Invoke-CityHub -Path "/user/code?phone=$Phone" -Method Post
    if (!$issued.success) { throw $issued.errorMsg }
    $code = docker compose exec -T redis redis-cli --raw GET "login:code:$Phone"
    if ($LASTEXITCODE -ne 0 -or !$code) { throw 'Cannot read the local demo code' }
    $login = Invoke-CityHub -Path '/user/login' -Method Post -Body @{ phone = $Phone; code = "$code".Trim() }
    if (!$login.success -or !$login.data) { throw "Login failed: $($login.errorMsg)" }
    $login.data
}

function Wait-OrderStatus {
    param([string]$OrderId, [string]$Token, [int]$Expected, [int]$TimeoutSeconds)

    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    do {
        $details = Invoke-CityHub -Path "/voucher-order/$OrderId" -Token $Token
        if ($details.success -and $details.data.status -eq $Expected) { return $details.data }
        Start-Sleep -Milliseconds 400
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "Order $OrderId did not reach status $Expected"
}

function Wait-OrderState {
    param([string]$OrderId, [string]$Token, [string]$Expected, [int]$TimeoutSeconds)

    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    do {
        $details = Invoke-CityHub -Path "/voucher-order/$OrderId" -Token $Token
        if ($details.success -and $details.data.state -eq $Expected) { return $details.data }
        Start-Sleep -Milliseconds 400
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "Order $OrderId did not reach intake state $Expected"
}

function Get-DemoStock {
    param([string]$VoucherId)
    $dbStock = docker compose exec -T -e MYSQL_PWD=cityhub_dev mysql mysql -N -s -u cityhub dingping -e "SELECT stock FROM tb_seckill_voucher WHERE voucher_id=$VoucherId"
    $redisStock = docker compose exec -T redis redis-cli --raw GET "seckill:stock:$VoucherId"
    @{ Db = "$dbStock".Trim(); Redis = "$redisStock".Trim() }
}

$buyer = Get-DemoToken '13800138010'
$other = Get-DemoToken '13800138011'
$buyerId = (Invoke-CityHub -Path '/user/me' -Token $buyer).data.id
$voucher = Invoke-CityHub -Path '/voucher/seckill' -Method Post -Body @{
    shopId = 1
    title = 'Local order smoke test'
    payValue = 200
    actualValue = 500
    type = 1
    stock = 2
    beginTime = (Get-Date).AddMinutes(-1).ToString('yyyy-MM-ddTHH:mm:ss')
    endTime = (Get-Date).AddHours(1).ToString('yyyy-MM-ddTHH:mm:ss')
}
if (!$voucher.success) { throw "Voucher creation failed: $($voucher.errorMsg)" }
$voucherId = $voucher.data

$order = Invoke-CityHub -Path "/voucher-order/seckill/$voucherId" -Method Post -Token $buyer
if (!$order.success -or $order.data -isnot [string]) {
    throw "Order acceptance failed or ID is not a string: $($order.errorMsg)"
}
$orderId = $order.data
$details = Wait-OrderStatus $orderId $buyer 1 20
if ($details.id -cne $orderId) { throw 'Order detail changed the order ID' }

$replay = '{"id":' + $orderId + ',"userId":' + $buyerId + ',"voucherId":' + $voucherId + '}'
$published = docker compose exec -T broker sh mqadmin sendMessage -n nameserver:9876 -t seckill-order-topic -p $replay 2>&1
if ($LASTEXITCODE -ne 0 -or "$published" -notmatch 'SEND_OK') {
    throw "Could not replay the order message: $published"
}
Start-Sleep -Seconds 2
$stock = docker compose exec -T -e MYSQL_PWD=cityhub_dev mysql mysql -N -s -u cityhub dingping -e "SELECT stock FROM tb_seckill_voucher WHERE voucher_id=$voucherId"
if ($LASTEXITCODE -ne 0 -or "$stock".Trim() -ne '1') { throw "Unexpected DB stock after replay: $stock" }

$duplicate = Invoke-CityHub -Path "/voucher-order/seckill/$voucherId" -Method Post -Token $buyer
$foreignOrder = Invoke-CityHub -Path "/voucher-order/$orderId" -Token $other
$foreignPay = Invoke-CityHub -Path "/voucher-order/pay/callback/$orderId" -Method Post -Token $other
if ($duplicate.success -or $foreignOrder.success -or $foreignPay.success) {
    throw 'Duplicate reservation or cross-account read/payment unexpectedly succeeded'
}
$payment = Invoke-CityHub -Path "/voucher-order/pay/callback/$orderId" -Method Post -Token $buyer
if (!$payment.success) { throw $payment.errorMsg }
$null = Wait-OrderStatus $orderId $buyer 2 5
Write-Output "PASS async order, MQ replay, duplicate reservation, account isolation and simulated payment ($orderId)"

if ($WaitForTimeout) {
    $unpaid = Invoke-CityHub -Path "/voucher-order/seckill/$voucherId" -Method Post -Token $other
    if (!$unpaid.success) { throw $unpaid.errorMsg }
    $null = Wait-OrderStatus $unpaid.data $other 4 90
    $null = Wait-OrderStatus $orderId $buyer 2 5
    Write-Output "PASS delayed timeout closes the unpaid order and leaves the paid order in status 2 ($($unpaid.data))"

    # 超时单同时归还数据库和 Redis 名额。
    $null = Wait-OrderState $unpaid.data $other 'RELEASED' 10
    $stockAfterTimeout = Get-DemoStock $voucherId
    if ($stockAfterTimeout.Db -ne '1' -or $stockAfterTimeout.Redis -ne '1') {
        throw "Timeout did not restore both stocks: $($stockAfterTimeout | ConvertTo-Json -Compress)"
    }

    # 取消后同一用户可再次购买；主动取消同样只归还一次 DB 与 Redis 库存。
    $repurchase = Invoke-CityHub -Path "/voucher-order/seckill/$voucherId" -Method Post -Token $other
    if (!$repurchase.success) { throw $repurchase.errorMsg }
    $null = Wait-OrderStatus $repurchase.data $other 1 20
    $cancel = Invoke-CityHub -Path "/voucher-order/$($repurchase.data)/cancel" -Method Post -Token $other
    if (!$cancel.success) { throw $cancel.errorMsg }
    $null = Wait-OrderStatus $repurchase.data $other 4 5
    $null = Wait-OrderState $repurchase.data $other 'RELEASED' 10
    $stockAfterCancel = Get-DemoStock $voucherId
    if ($stockAfterCancel.Db -ne '1' -or $stockAfterCancel.Redis -ne '1') {
        throw "Manual cancellation did not restore both stocks: $($stockAfterCancel | ConvertTo-Json -Compress)"
    }

    # 模拟退款：已支付订单变为已退款，并再次释放该用户资格和两个库存。
    $refund = Invoke-CityHub -Path "/voucher-order/$orderId/refund" -Method Post -Token $buyer
    if (!$refund.success) { throw $refund.errorMsg }
    $null = Wait-OrderStatus $orderId $buyer 6 5
    $null = Wait-OrderState $orderId $buyer 'RELEASED' 10
    $stockAfterRefund = Get-DemoStock $voucherId
    if ($stockAfterRefund.Db -ne '2' -or $stockAfterRefund.Redis -ne '2') {
        throw "Refund did not restore both stocks: $($stockAfterRefund | ConvertTo-Json -Compress)"
    }

    $buyerAgain = Invoke-CityHub -Path "/voucher-order/seckill/$voucherId" -Method Post -Token $buyer
    if (!$buyerAgain.success) { throw "Refunded buyer could not reserve again: $($buyerAgain.errorMsg)" }
    $null = Wait-OrderStatus $buyerAgain.data $buyer 1 20
    $buyerCancel = Invoke-CityHub -Path "/voucher-order/$($buyerAgain.data)/cancel" -Method Post -Token $buyer
    if (!$buyerCancel.success) { throw $buyerCancel.errorMsg }
    $null = Wait-OrderStatus $buyerAgain.data $buyer 4 5
    $null = Wait-OrderState $buyerAgain.data $buyer 'RELEASED' 10
    $finalStock = Get-DemoStock $voucherId
    if ($finalStock.Db -ne '2' -or $finalStock.Redis -ne '2') {
        throw "Final stock is inconsistent: $($finalStock | ConvertTo-Json -Compress)"
    }

    # 订单中心、筛选、分页、时间线和管理员鉴权。
    $page = Invoke-CityHub -Path '/voucher-order/my?status=4&size=1' -Token $other
    if (!$page.success -or $page.data.total -lt 3 -or $page.data.records.Count -ne 1 -or !$page.data.hasMore) {
        throw "Order center page validation failed: $($page | ConvertTo-Json -Depth 6 -Compress)"
    }
    $timeline = Invoke-CityHub -Path "/voucher-order/$($repurchase.data)/timeline" -Token $other
    foreach ($eventType in 'ORDER_ACCEPTED', 'ORDER_PUBLISHED', 'ORDER_CREATED', 'ORDER_CANCELED', 'STOCK_RELEASED') {
        if ($timeline.data.eventType -notcontains $eventType) {
            throw "Order timeline is missing $eventType"
        }
    }
    $denied = Invoke-WebRequest -Uri "$BaseUrl/admin/orders/dead-letters" -SkipHttpErrorCheck -TimeoutSec 8
    if ([int]$denied.StatusCode -ne 401) {
        throw "Admin endpoint did not reject an anonymous request with HTTP 401: $($denied.StatusCode)"
    }
    if ($AdminToken) {
        $admin = Invoke-CityHub -Path '/admin/orders/dead-letters' -Headers @{ 'X-Admin-Token' = $AdminToken }
        if (!$admin.success) { throw "Admin token was rejected: $($admin.errorMsg)" }
    }
    Write-Output "PASS cancel, refund, repurchase, Redis stock recovery, order center, timeline and admin auth"
}

